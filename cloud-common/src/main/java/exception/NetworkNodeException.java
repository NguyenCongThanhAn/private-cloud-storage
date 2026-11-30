package exception;


public class NetworkNodeException extends CloudException {
    public NetworkNodeException(String errorCode, String message) {
        super(errorCode, message);
    }

    public NetworkNodeException(String errorCode, String message, Throwable cause) {
        super(errorCode, message, cause);
    }
}
