package com.company.policy.common.api;

import com.company.policy.common.exception.ApiException;
import java.util.function.Supplier;

/** ERP 列表从第 1 页起算，每页 1 至 100 条，校验失败时使用调用接口的错误。 */
public final class Pagination {
    private Pagination() {}

    public static long offset(int page, int pageSize, Supplier<ApiException> invalidPage) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw invalidPage.get();
        }
        return (page - 1L) * pageSize;
    }
}
