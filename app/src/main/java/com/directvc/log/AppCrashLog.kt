package com.directvc.log

/**
 * Requirement 5: Log error type plus top com.directvc class, method and line.
 * Never log the exception message.
 */
fun DeviceLog.logAppCrash(throwable: Throwable) {
    val errorType = throwable.javaClass.simpleName
    val directVcElement = throwable.stackTrace.firstOrNull { element ->
        element.className.startsWith("com.directvc")
    } ?: throwable.stackTrace.firstOrNull()

    val location = if (directVcElement != null) {
        "class=${directVcElement.className} method=${directVcElement.methodName} line=${directVcElement.lineNumber}"
    } else {
        "class=unknown method=unknown line=0"
    }

    logEntry("APP_CRASH", "type=$errorType $location")
}
