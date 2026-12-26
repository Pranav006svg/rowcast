package rowcast.index;

/** A value that cannot be indexed because its key would take too much of a tree node. */
public final class KeyTooLongException extends RuntimeException {
    KeyTooLongException(int length) {
        super(
                "an indexed value can take at most "
                        + KeyFormat.MAX_LENGTH
                        + " bytes, but this one takes "
                        + length);
    }
}
