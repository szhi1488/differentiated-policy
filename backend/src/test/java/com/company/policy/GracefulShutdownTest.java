package com.company.policy;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.policy.service.PolicyDeliveryWorker;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

class GracefulShutdownTest {
    private static final String URL =
            "jdbc:h2:mem:shutdown;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";

    @Test
    void closesOnlyAfterHttpAndAllThreeSchedulersFinishTheirTransactions() throws Exception {
        try (var context =
                (ServletWebServerApplicationContext)
                        new SpringApplicationBuilder(PolicyApplication.class, Writes.class)
                                .run(
                                        "--spring.config.import=",
                                        "--server.address=127.0.0.1",
                                        "--server.port=0",
                                        "--spring.datasource.url=" + URL,
                                        "--spring.datasource.driver-class-name=org.h2.Driver",
                                        "--spring.datasource.username=sa",
                                        "--spring.datasource.password=",
                                        "--spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql",
                                        "--spring.lifecycle.timeout-per-shutdown-phase=100ms",
                                        "--feishu.tenant-key=",
                                        "--feishu.policy-callback-mode=http",
                                        "--jackyun.import-scheduling-enabled=false",
                                        "--jackyun.clean-scheduling-enabled=false",
                                        "--policy.review-delivery-enabled=true",
                                        "--policy.finance-sync.enabled=true",
                                        "--policy.finance-sync.db-url=")) {
            var writes = context.getBean(Writes.class);
            int port = context.getWebServer().getPort();
            var request =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/test/write"))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build();
            var response =
                    HttpClient.newHttpClient()
                            .sendAsync(request, HttpResponse.BodyHandlers.discarding());
            var tasks = new ArrayList<Future<?>>();
            try {
                for (String name : List.of("taskScheduler", "financeSyncScheduler")) {
                    var scheduler = context.getBean(name, ThreadPoolTaskScheduler.class);
                    tasks.add(scheduler.submit(() -> writes.write(name, writes.finishJobs)));
                }
                assertThat(writes.entered.await(8, SECONDS)).isTrue();
                var stopped = CompletableFuture.runAsync(context::close);
                await().atMost(Duration.ofSeconds(5))
                        .until(
                                () -> {
                                    try (var socket = new Socket()) {
                                        socket.connect(
                                                new InetSocketAddress("127.0.0.1", port), 300);
                                        return false;
                                    } catch (ConnectException refused) {
                                        return true;
                                    }
                                });
                assertThatExceptionOfType(TimeoutException.class)
                        .isThrownBy(() -> stopped.get(400, MILLISECONDS));
                writes.finishHttp.countDown();
                assertThat(response.get(5, SECONDS).statusCode()).isEqualTo(204);
                assertThatExceptionOfType(TimeoutException.class)
                        .isThrownBy(() -> stopped.get(400, MILLISECONDS));
                writes.finishJobs.countDown();
                for (var task : tasks) task.get(5, SECONDS);
                stopped.get(5, SECONDS);
                assertThat(writes.deliveryClaims.get()).as("关服后不再领取下一条投递").isOne();
            } finally {
                writes.finishHttp.countDown();
                writes.finishJobs.countDown();
            }
        }
        var reader = new JdbcTemplate(new DriverManagerDataSource(URL, "sa", ""));
        assertThat(
                        reader.queryForList(
                                "SELECT open_id FROM user_info WHERE name='已完成'", String.class))
                .containsExactlyInAnyOrder("http", "taskScheduler", "policyDeliveryScheduler");
        assertThat(reader.queryForObject("SELECT COUNT(*) FROM user_info", Integer.class))
                .isEqualTo(3);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Writes {
        final CountDownLatch entered = new CountDownLatch(4);
        final CountDownLatch finishHttp = new CountDownLatch(1);
        final CountDownLatch finishJobs = new CountDownLatch(1);
        final AtomicInteger deliveryClaims = new AtomicInteger();
        private final JdbcTemplate jdbc;
        private final TransactionTemplate tx;

        Writes(JdbcTemplate jdbc, TransactionTemplate tx) {
            this.jdbc = jdbc;
            this.tx = tx;
        }

        @Bean
        @Primary
        PolicyDeliveryWorker pendingDeliveries() {
            var worker = mock(PolicyDeliveryWorker.class);
            when(worker.processOne())
                    .thenAnswer(
                            call -> {
                                if (deliveryClaims.incrementAndGet() > 1) return false;
                                write("policyDeliveryScheduler", finishJobs);
                                return true;
                            });
            return worker;
        }

        @Bean
        RouterFunction<ServerResponse> writeRoute() {
            return RouterFunctions.route()
                    .POST(
                            "/test/write",
                            request -> {
                                write("http", finishHttp);
                                return ServerResponse.noContent().build();
                            })
                    .build();
        }

        void write(String id, CountDownLatch proceed) {
            tx.executeWithoutResult(
                    status -> {
                        jdbc.update(
                                "INSERT INTO user_info(tenant_key,open_id,name) VALUES('test',?,'进行中')",
                                id);
                        entered.countDown();
                        try {
                            if (!proceed.await(15, SECONDS))
                                throw new IllegalStateException("关服测试等待超时");
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("关服中断了写入", e);
                        }
                        jdbc.update("UPDATE user_info SET name='已完成' WHERE open_id=?", id);
                        if (id.equals("financeSyncScheduler")) status.setRollbackOnly();
                    });
        }
    }
}
