package exception;


public class StorageException extends CloudException {
    public StorageException(String errorCode, String message) {
        super(errorCode, message);
    }

    public StorageException(String errorCode, String message, Throwable cause) {
        super(errorCode, message, cause);
    }
}
