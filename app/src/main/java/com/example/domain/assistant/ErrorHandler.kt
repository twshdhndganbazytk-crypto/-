package com.example.domain.assistant

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

enum class AssistantErrorCode {
    OFFLINE,
    UNCONFIGURED,
    TIMEOUT,
    NETWORK_ERROR,
    EMPTY_RESPONSE,
    SERVER_OR_QUOTA,
    UNKNOWN
}

data class AssistantErrorInfo(
    val code: AssistantErrorCode,
    val persianMessage: String,
    val englishMessage: String,
    val isRetryable: Boolean,
    val marksServiceUnavailable: Boolean
)

/**
 * Centralized ErrorHandler converting inference results and exceptions into
 * structured, honest, localized error states with retry guidance.
 */
class ErrorHandler {

    fun mapInferenceResult(result: AiInferenceResult, providerName: String): AssistantErrorInfo =
        when (result) {
            is AiInferenceResult.NotConfigured -> AssistantErrorInfo(
                code = AssistantErrorCode.UNCONFIGURED,
                persianMessage = "ارائه‌دهنده هوش مصنوعی ($providerName) در این محیط پیکربندی نشده است؛ بخش‌های اجرایی محلی همچنان فعال هستند.",
                englishMessage = "External AI provider ($providerName) is not configured in this environment.",
                isRetryable = false,
                marksServiceUnavailable = true
            )

            is AiInferenceResult.Timeout -> AssistantErrorInfo(
                code = AssistantErrorCode.TIMEOUT,
                persianMessage = "پاسخ‌گویی سرویس هوش مصنوعی بیش از حد معمول طول کشید (Timeout). پیام شما ذخیره شد؛ لطفاً دوباره تلاش کنید.",
                englishMessage = "The AI service timed out. Your message is saved; please retry.",
                isRetryable = true,
                marksServiceUnavailable = false
            )

            is AiInferenceResult.EmptyResponse -> AssistantErrorInfo(
                code = AssistantErrorCode.EMPTY_RESPONSE,
                persianMessage = "پاسخ معتبری از سرویس هوش مصنوعی دریافت نشد. لطفاً دوباره تلاش کنید.",
                englishMessage = "No valid response was returned by the AI service. Please try again.",
                isRetryable = true,
                marksServiceUnavailable = false
            )

            is AiInferenceResult.Failure -> mapException(result.throwable)

            is AiInferenceResult.Success -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "خطای غیرمنتظره در پردازش پاسخ.",
                englishMessage = "Unexpected response error.",
                isRetryable = true,
                marksServiceUnavailable = false
            )
        }

    fun mapUnavailable(snapshot: AiAvailabilitySnapshot): AssistantErrorInfo {
        return when (snapshot.status) {
            AiAvailabilityStatus.OFFLINE -> AssistantErrorInfo(
                code = AssistantErrorCode.OFFLINE,
                persianMessage = snapshot.reasonMessage
                    ?: "سرویس هوش مصنوعی در حال حاضر در دسترس نیست (اتصال اینترنت برقرار نیست). لطفاً پس از برقراری اتصال دوباره تلاش کنید.",
                englishMessage = "The AI service is currently unavailable because there is no internet connection.",
                isRetryable = true,
                marksServiceUnavailable = true
            )

            AiAvailabilityStatus.UNCONFIGURED -> AssistantErrorInfo(
                code = AssistantErrorCode.UNCONFIGURED,
                persianMessage = snapshot.reasonMessage
                    ?: "سرویس هوش مصنوعی در این محیط پیکربندی نشده است.",
                englishMessage = "The AI service is not configured in this environment.",
                isRetryable = false,
                marksServiceUnavailable = true
            )

            AiAvailabilityStatus.TEMPORARILY_UNAVAILABLE -> AssistantErrorInfo(
                code = AssistantErrorCode.SERVER_OR_QUOTA,
                persianMessage = snapshot.reasonMessage
                    ?: "موتور هوش مصنوعی موقتاً در دسترس نیست. لطفاً وضعیت اتصال را بررسی کرده و تلاش مجدد بزنید.",
                englishMessage = "The AI service is temporarily unavailable. Please retry.",
                isRetryable = true,
                marksServiceUnavailable = true
            )

            AiAvailabilityStatus.AVAILABLE -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "سرویس هوش مصنوعی آماده است.",
                englishMessage = "AI service is available.",
                isRetryable = false,
                marksServiceUnavailable = false
            )
        }
    }

    fun mapException(throwable: Throwable): AssistantErrorInfo {
        val msg = throwable.message.orEmpty().lowercase()
        return when {
            throwable is UnknownHostException || throwable is IOException || msg.contains("network") || msg.contains("unable to resolve host") ->
                AssistantErrorInfo(
                    code = AssistantErrorCode.NETWORK_ERROR,
                    persianMessage = "خطا در اتصال شبکه هنگام ارتباط با هوش مصنوعی. پیام شما حفظ شده است؛ لطفاً دوباره تلاش کنید.",
                    englishMessage = "Network error while contacting the AI service. Please retry.",
                    isRetryable = true,
                    marksServiceUnavailable = true
                )

            throwable is SocketTimeoutException || msg.contains("timeout") ->
                AssistantErrorInfo(
                    code = AssistantErrorCode.TIMEOUT,
                    persianMessage = "زمان انتظار برای دریافت پاسخ به پایان رسید. لطفاً دوباره تلاش کنید.",
                    englishMessage = "Request timed out. Please retry.",
                    isRetryable = true,
                    marksServiceUnavailable = false
                )

            msg.contains("403") || msg.contains("app check") || msg.contains("quota") || msg.contains("429") ->
                AssistantErrorInfo(
                    code = AssistantErrorCode.SERVER_OR_QUOTA,
                    persianMessage = "درخواست توسط سرویس ابری هوش مصنوعی رد شد یا سهمیه موقت پر شده است. لطفاً کمی بعد دوباره تلاش کنید.",
                    englishMessage = "AI service request rejected or quota exceeded.",
                    isRetryable = true,
                    marksServiceUnavailable = true
                )

            else -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "در حال حاضر امکان دریافت پاسخ از سرویس هوش مصنوعی وجود ندارد. لطفاً دوباره تلاش کنید.",
                englishMessage = "Could not reach the AI service right now. Please try again.",
                isRetryable = true,
                marksServiceUnavailable = false
            )
        }
    }
}
