package com.alvaro.musicly.data.cloud

/** Error de nube clasificado para mostrar un mensaje claro y reintentar. */
class CloudException(val kind: Kind, cause: Throwable? = null) :
    Exception(kind.name, cause) {

    enum class Kind {
        NOT_CONFIGURED,
        INVALID_KEY,
        NOT_PUBLIC_OR_MISSING,
        QUOTA,
        OFFLINE,
        INVALID_LINK,
        ALREADY_LINKED,
        DOWNLOAD_FAILED,
    }
}

enum class DriveErrorKind {
    AUTH,
    NOT_FOUND,
    QUOTA,
    NETWORK,
    OTHER,
}

class DriveException(val kind: DriveErrorKind, message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    fun toCloudException(): CloudException = when (kind) {
        DriveErrorKind.AUTH -> CloudException(CloudException.Kind.INVALID_KEY, this)
        DriveErrorKind.NOT_FOUND -> CloudException(CloudException.Kind.NOT_PUBLIC_OR_MISSING, this)
        DriveErrorKind.QUOTA -> CloudException(CloudException.Kind.QUOTA, this)
        DriveErrorKind.NETWORK -> CloudException(CloudException.Kind.OFFLINE, this)
        DriveErrorKind.OTHER -> CloudException(CloudException.Kind.DOWNLOAD_FAILED, this)
    }
}
