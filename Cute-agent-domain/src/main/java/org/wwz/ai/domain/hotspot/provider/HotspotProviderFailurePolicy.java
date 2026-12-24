package org.wwz.ai.domain.hotspot.provider;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 服务商账号/额度拒绝判定：只有确认账号或预算被拒时才暂停服务商，普通限流不暂停。
 */
public final class HotspotProviderFailurePolicy {

    private static final Pattern HTTP_ERROR = Pattern.compile(
            "(?:^|\\s)HTTP\\s+(\\d{3})(?::|\\s|$)\\s*([\\s\\S]*)$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> SPENDING_CODES = Set.of(
            "GoUsageLimitError", "FreeUsageLimitError", "CreditLimitExceeded",
            "credit_balance_exhausted", "organization_usage_limit_exceeded",
            "organization_spend_limit_exceeded", "project_spend_limit_exceeded",
            "CommodityNotPurchased", "PrepaidBillOverdue", "PostpaidBillOverdue",
            "BudgetLimitExceeded");
    private static final Set<String> ZHIPU_QUOTA_CODES = Set.of(
            "1113", "1308", "1309", "1310", "1311", "1314", "1315",
            "1316", "1317", "1318", "1319", "1320", "1321");
    private static final Set<String> DASHSCOPE_QUOTA_CODES = Set.of(
            "CommodityNotPurchased", "PrepaidBillOverdue",
            "PostpaidBillOverdue", "BudgetLimitExceeded");

    private HotspotProviderFailurePolicy() {
    }

    public static boolean providerAccessRefused(String service, String error) {
        if (error == null || error.isBlank()) {
            return false;
        }
        Matcher http = HTTP_ERROR.matcher(error);
        if (!http.find()) {
            return false;
        }
        int status = Integer.parseInt(http.group(1));
        if (status == 401 || status == 402 || status == 403) {
            return true;
        }
        if (status != 429) {
            return false;
        }
        String detail = http.group(2);
        JSONObject parsed = parseJson(detail);
        String code = parsed == null ? "" : firstText(parsed, "code", "type");
        String message = parsed == null ? detail : firstText(parsed, "message");
        if (SPENDING_CODES.contains(code)) {
            return true;
        }
        if ("zhipu".equalsIgnoreCase(service) && ZHIPU_QUOTA_CODES.contains(code)) {
            return true;
        }
        if ("dashscope".equalsIgnoreCase(service)
                && (DASHSCOPE_QUOTA_CODES.contains(code)
                || "Free allocated quota exceeded.".equalsIgnoreCase(
                message == null ? "" : message.trim()))) {
            return true;
        }
        String lower = (message == null ? "" : message).toLowerCase(Locale.ROOT);
        return lower.contains("insufficient balance")
                || lower.contains("insufficient account balance")
                || lower.contains("insufficient credit balance")
                || lower.contains("credit balance exhausted")
                || lower.contains("balance exhausted")
                || (lower.contains("账户") && lower.contains("欠费"))
                || lower.contains("余额不足");
    }

    public static boolean providerSpendingRefused(String service, String error) {
        if (error == null || error.isBlank()) {
            return false;
        }
        Matcher http = HTTP_ERROR.matcher(error);
        if (!http.find()) {
            return false;
        }
        int status = Integer.parseInt(http.group(1));
        if (status == 402) {
            return true;
        }
        return status == 429 && providerAccessRefused(service, error);
    }

    public static String stopKey(String service, String model) {
        if (service == null || service.isBlank()) {
            return "provider.stop.unknown";
        }
        return "provider.stop." + service
                + (model == null || model.isBlank() ? "" : ":" + model.trim());
    }

    private static JSONObject parseJson(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        try {
            Object parsed = JSON.parse(detail);
            if (!(parsed instanceof JSONObject root)) {
                return null;
            }
            Object nested = root.get("error");
            if (nested instanceof JSONObject errorObject) {
                return new JSONObject(errorObject);
            }
            return root;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String firstText(JSONObject object, String... keys) {
        for (String key : keys) {
            Object value = object.get(key);
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return null;
    }
}
