package com.company.policy.common.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.policy.common.exception.ApiException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

class PaginationTest {
    @ParameterizedTest
    @CsvSource({"1,1,0", "2,100,100", "2147483647,100,214748364600"})
    void calculatesTheOffsetWithoutOverflow(int page, int size, long expected) {
        assertThat(
                        Pagination.offset(
                                page,
                                size,
                                () -> {
                                    throw new AssertionError("有效分页无需构造错误");
                                }))
                .isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"0,10", "-1,1", "1,0", "1,-1", "1,101"})
    void invalidPageUsesTheCallingApisError(int page, int size) {
        var error = new ApiException(HttpStatus.BAD_REQUEST, "CATALOG_INVALID_FILTER", "商品查询参数无效。");
        assertThatThrownBy(() -> Pagination.offset(page, size, () -> error)).isSameAs(error);
    }
}
