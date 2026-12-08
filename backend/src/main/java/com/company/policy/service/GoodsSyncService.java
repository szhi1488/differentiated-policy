package com.company.policy.service;

import com.company.policy.dto.GoodsSyncRequest;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.GoodsSyncResponse;
import com.company.policy.vo.GoodsSyncResponse.Overview;
import com.company.policy.vo.GoodsSyncResponse.Source;
import com.company.policy.vo.GoodsSyncResponse.SourceBrands;
import com.company.policy.vo.PageResponse;
import java.time.LocalDate;

/** 管理吉客云源商品的分页导入和断点续跑，并提供已导入商品查询。 */
public interface GoodsSyncService {
    /** 返回源商品导入或清洗页面可选的负责品牌。 */
    SourceBrands sourceBrands(CurrentUserResponse session);

    /** 查询当前账套是否可导入，以及各品牌最近一次导入任务的状态。 */
    Overview overview(CurrentUserResponse session);

    /** 按指定品牌、导入模式和日期发起源商品导入任务。 */
    GoodsSyncResponse start(CurrentUserResponse session, GoodsSyncRequest request);

    /** 核对版本后，从已保存的断点继续暂停的导入任务。 */
    GoodsSyncResponse resume(CurrentUserResponse session, long id, int version);

    /** 核对品牌和版本后取消排队、运行或暂停的导入，清除本批次的暂存商品。 */
    GoodsSyncResponse cancel(CurrentUserResponse session, long id, int version);

    /** 按品牌、建档日期和关键词分页查询已入库的源商品。 */
    PageResponse<Source> sources(
            CurrentUserResponse session,
            String brand,
            String keyword,
            LocalDate createdDate,
            int page,
            int size);

    /** 每次读取一页，暂存分页原文并更新游标，末阶段结束后在一个事务中发布整批商品。 */
    void processNextPage();
}
