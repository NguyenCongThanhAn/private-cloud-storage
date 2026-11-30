package exception;


public class CloudException extends RuntimeException {
    private final String errorCode;

    public CloudException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public CloudException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
