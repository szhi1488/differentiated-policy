package com.company.policy.support.policy;

import java.util.Locale;

/** 对外政策单号取申请 ID，至少六位，超过六位时完整显示。 */
public final class PolicyNumber {
    private PolicyNumber() {}

    public static String format(long id) {
        return String.format(Locale.ROOT, "ZC-%06d", id);
    }
}
