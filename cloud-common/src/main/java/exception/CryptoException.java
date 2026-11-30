package exception;


public class CryptoException extends CloudException {
    public CryptoException(String errorCode, String message) {
        super(errorCode, message);
    }

    public CryptoException(String errorCode, String message, Throwable cause) {
        super(errorCode, message, cause);
    }
}
