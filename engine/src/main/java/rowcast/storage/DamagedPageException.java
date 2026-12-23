package rowcast.storage;

/** A page whose bytes are not the ones that were written. The engine reports it, never guesses. */
public final class DamagedPageException extends RuntimeException {
    public DamagedPageException(int pageId, String reason) {
        super("page " + pageId + " is damaged: " + reason);
    }
}
