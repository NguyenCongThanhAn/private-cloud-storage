package exception;


public class SyncConflictException extends CloudException {
    public SyncConflictException(String errorCode, String message) {
        super(errorCode, message);
    }
}
