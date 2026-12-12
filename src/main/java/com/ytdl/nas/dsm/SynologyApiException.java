package com.ytdl.nas.dsm;

import java.io.IOException;

/**
 * Structured Synology DSM Web API error with semantic predicates for session expiration
 * ({@code 106/107/119}), 2FA OTP requirement ({@code 403/406}), and authentication circuit-breaker
 * errors ({@code 400/401/402/404/407/408/409}) that must NEVER be automatically retried.
 */
public final class SynologyApiException extends IOException {

    private final int errorCode;
    private final String apiName;
    private final String method;
    private final String userMessage;

    public SynologyApiException(int errorCode, String apiName, String method, String userMessage) {
        this(errorCode, apiName, method, userMessage, null);
    }

    public SynologyApiException(int errorCode,
                                String apiName,
                                String method,
                                String userMessage,
                                Throwable cause) {
        super(formatMessage(errorCode, apiName, method, userMessage), cause);
        this.errorCode = errorCode;
        this.apiName = apiName != null ? apiName : "";
        this.method = method != null ? method : "";
        this.userMessage = (userMessage != null && !userMessage.trim().isEmpty())
                ? userMessage.trim()
                : describeErrorCode(apiName, errorCode);
    }

    public int getErrorCode() {
        return errorCode;
    }

    public String getApiName() {
        return apiName;
    }

    public String getMethod() {
        return method;
    }

    public String getUserMessage() {
        return userMessage;
    }

    /**
     * DSM session expired / invalid SID ({@code 106}, {@code 107}, {@code 119}) — safe for a
     * single silent re-login retry.
     */
    public boolean isSessionExpired() {
        return errorCode == 106 || errorCode == 107 || errorCode == 119;
    }

    /**
     * DSM 2-step verification (OTP) required ({@code 403}) or enforced ({@code 406}).
     */
    public boolean isOtpRequired() {
        return isAuthApi() && (errorCode == 403 || errorCode == 406);
    }

    /**
     * Authentication hard failures that MUST immediately circuit-break with ZERO automatic retry
     * to prevent DSM auto-block (IP ban, Error {@code 407}).
     */
    public boolean isAuthCircuitBreaker() {
        if (!isAuthApi()) {
            return false;
        }
        return errorCode == 400
                || errorCode == 401
                || errorCode == 402
                || errorCode == 404
                || errorCode == 407
                || errorCode == 408
                || errorCode == 409;
    }

    private boolean isAuthApi() {
        return "SYNO.API.Auth".equalsIgnoreCase(apiName);
    }

    private static String formatMessage(int errorCode, String apiName, String method, String userMessage) {
        String desc = (userMessage != null && !userMessage.trim().isEmpty())
                ? userMessage.trim()
                : describeErrorCode(apiName, errorCode);
        String scope = (apiName != null && !apiName.isEmpty())
                ? (method != null && !method.isEmpty() ? apiName + "." + method : apiName)
                : "DSM API";
        return scope + " failed (code " + errorCode + "): " + desc;
    }

    public static String describeErrorCode(String apiName, int code) {
        if ("SYNO.API.Auth".equalsIgnoreCase(apiName)) {
            switch (code) {
                case 400: return "账号或密码错误（已熔断，不自动重试）";
                case 401: return "该群晖账号已被禁用";
                case 402: return "该账号无权访问此服务";
                case 403: return "需要输入 6 位双重验证（2FA / OTP）动态码";
                case 404: return "2FA 验证码错误，请重试";
                case 406: return "群晖已强制要求双重验证（2FA）";
                case 407: return "当前 IP 已被群晖自动封锁（请到 DSM 安全性设置中解除封锁）";
                case 408: return "过期密码无法修改";
                case 409: return "账号密码已过期，请先登录 DSM 网页修改密码";
                default: break;
            }
        }
        if (apiName != null && apiName.startsWith("SYNO.FileStation")) {
            switch (code) {
                case 400: return "无效的文件操作参数";
                case 401: return "未知的 File Station 文件系统错误";
                case 402: return "群晖系统繁忙，请稍后重试";
                case 403: return "目标目录或文件权限不足";
                case 404: return "指定的群晖文件或目录不存在";
                case 407: return "操作被拒绝（目标权限受限）";
                case 408: return "目标路径不存在或文件名非法";
                case 414: return "同名文件或目录已存在";
                case 1100: return "创建文件夹失败（请检查共享目录写权限）";
                case 1101: return "目录路径层级过深或名称非法";
                case 1800: return "上传请求 Content-Length 缺失或不匹配（DSM 禁止分块流式上传）";
                case 1801: return "上传超时，请检查局域网连接";
                case 1802: return "上传的 multipart 表单缺少文件字段";
                case 1803: return "上传连接中断";
                case 1804: return "文件超过群晖上传大小限制";
                case 1805: return "目标同名文件已存在且未开启覆盖";
                default: break;
            }
        }
        if (apiName != null && apiName.startsWith("SYNO.DownloadStation")) {
            switch (code) {
                case 400: return "Download Station 上传文件失败";
                case 401: return "Download Station 任务数已达上限";
                case 402: return "目标下载目录拒绝访问（请检查共享目录权限及路径格式）";
                case 403: return "目标下载目录不存在";
                case 404: return "指定的 Download Station 任务不存在";
                case 405: return "无效的任务操作";
                case 406: return "未配置默认下载目录";
                default: break;
            }
        }
        switch (code) {
            case 100: return "未知 DSM 错误";
            case 101: return "无效的请求参数";
            case 102: return "请求的 API 不存在（对应群晖套件可能未安装）";
            case 103: return "请求的方法不支持";
            case 104: return "请求的 API 版本不被当前 DSM 支持";
            case 105: return "当前会话权限不足（或缺少 X-SYNO-TOKEN）";
            case 106: return "DSM 会话超时";
            case 107: return "DSM 会话被另一处登录中断";
            case 119: return "DSM 会话 SID 无效或已过期";
            case 120: return "请求参数包含非法字符";
            default: return "DSM 返回错误码 " + code;
        }
    }
}
