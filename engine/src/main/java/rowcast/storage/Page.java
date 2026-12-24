package rowcast.storage;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * One 4 KB slotted page. The slot list grows forward after the header, rows grow backward from the
 * end, and the free space is between them. A row is known by its slot number. The slot says where
 * the bytes are, so rows can move inside the page and keep their number.
 *
 * <pre>
 * byte  0  checksum of bytes 4 to 4095
 * byte  4  page number
 * byte  8  log position of the last change; zero until there is a log
 * byte 16  number of slots
 * byte 18  where the lowest row starts
 * byte 20  bytes left behind by removed rows
 * byte 22  unused, zero
 * byte 24  slots: start and length of each row, two bytes each; start 0 means an empty slot
 * </pre>
 */
public final class Page {
    /** The largest row that fits in an empty page, next to its slot. */
    public static final int MAX_ROW = Storage.PAGE_SIZE - Page.HEADER - Page.SLOT;

    private static final int HEADER = 24;
    private static final int SLOT = 4;

    private static final int CHECKSUM = 0;
    private static final int NUMBER = 4;
    private static final int SLOT_COUNT = 16;
    private static final int ROWS_START = 18;
    private static final int LEFT_BEHIND = 20;

    private final byte[] bytes = new byte[Storage.PAGE_SIZE];
    private final ByteBuffer buffer = ByteBuffer.wrap(bytes);
    private final CRC32 crc = new CRC32();

    /** The bytes themselves, for storage to fill or save. */
    byte[] bytes() {
        return bytes;
    }

    /** Clears everything and makes this the empty page with the given number. */
    void format(int number) {
        Arrays.fill(bytes, (byte) 0);
        buffer.putInt(NUMBER, number);
        buffer.putShort(ROWS_START, (short) Storage.PAGE_SIZE);
    }

    void stampChecksum() {
        buffer.putInt(CHECKSUM, checksum());
    }

    /** False if the bytes changed since the checksum was last stamped. */
    boolean checksumMatches() {
        return buffer.getInt(CHECKSUM) == checksum();
    }

    void verify(int expectedNumber) {
        int stored = buffer.getInt(CHECKSUM);
        int actual = checksum();
        if (stored != actual) {
            throw new DamagedPageException(
                    expectedNumber,
                    "its checksum is "
                            + Integer.toHexString(stored)
                            + " but its bytes give "
                            + Integer.toHexString(actual));
        }
        // A good page in the wrong place has a correct checksum, so the number is checked too.
        if (number() != expectedNumber) {
            throw new DamagedPageException(expectedNumber, "it holds page " + number());
        }
    }

    private int checksum() {
        crc.reset();
        crc.update(bytes, NUMBER, Storage.PAGE_SIZE - NUMBER);
        return (int) crc.getValue();
    }

    public int number() {
        return buffer.getInt(NUMBER);
    }

    /** Slots in use or empty. Slot numbers run from 0 to one less than this. */
    public int slotCount() {
        return buffer.getShort(SLOT_COUNT);
    }

    /** Bytes not used by the header, slots or rows, wherever they are in the page. */
    public int freeSpace() {
        return gap() + buffer.getShort(LEFT_BEHIND);
    }

    /** The free bytes between the slot list and the rows, the only place a new row can go. */
    private int gap() {
        return rowsStart() - (HEADER + SLOT * slotCount());
    }

    private int rowsStart() {
        return buffer.getShort(ROWS_START);
    }

    /** Stores a row and returns its slot, or -1 if this page does not have enough space left. */
    public int insert(byte[] row) {
        if (row.length == 0) throw new IllegalArgumentException("a row cannot be empty");
        if (row.length > MAX_ROW) throw new RowTooLargeException(row.length);

        int slot = firstEmptySlot();
        boolean newSlot = slot == slotCount();
        int needed = row.length + (newSlot ? SLOT : 0);
        if (needed > freeSpace()) return -1;
        if (needed > gap()) closeGaps();

        int start = rowsStart() - row.length;
        System.arraycopy(row, 0, bytes, start, row.length);
        buffer.putShort(ROWS_START, (short) start);
        if (newSlot) buffer.putShort(SLOT_COUNT, (short) (slot + 1));
        setSlot(slot, start, row.length);
        return slot;
    }

    public boolean hasRow(int slot) {
        return slot >= 0 && slot < slotCount() && start(slot) != 0;
    }

    /** The row's own bytes inside the page, not a copy: writing to them changes the page. */
    public ByteBuffer row(int slot) {
        checkRow(slot);
        return ByteBuffer.wrap(bytes, start(slot), length(slot)).slice();
    }

    /**
     * Frees the row's space. Its slot may be given to a later row, so nothing may still refer to
     * it.
     */
    public void remove(int slot) {
        checkRow(slot);
        int left = buffer.getShort(LEFT_BEHIND) + length(slot);
        buffer.putShort(LEFT_BEHIND, (short) left);
        setSlot(slot, 0, 0);
    }

    /** Slides all rows to the end of the page. Slots get new positions but keep their numbers. */
    private void closeGaps() {
        byte[] old = bytes.clone();
        int start = Storage.PAGE_SIZE;
        for (int slot = 0; slot < slotCount(); slot++) {
            if (!hasRow(slot)) continue;
            int length = length(slot);
            start -= length;
            System.arraycopy(old, start(slot), bytes, start, length);
            setSlot(slot, start, length);
        }
        buffer.putShort(ROWS_START, (short) start);
        buffer.putShort(LEFT_BEHIND, (short) 0);
    }

    private int firstEmptySlot() {
        int slot = 0;
        while (slot < slotCount() && start(slot) != 0) slot++;
        return slot;
    }

    private void checkRow(int slot) {
        if (!hasRow(slot)) {
            throw new IllegalArgumentException("page " + number() + " has no row in slot " + slot);
        }
    }

    private int start(int slot) {
        return buffer.getShort(HEADER + SLOT * slot);
    }

    private int length(int slot) {
        return buffer.getShort(HEADER + SLOT * slot + 2);
    }

    private void setSlot(int slot, int start, int length) {
        buffer.putShort(HEADER + SLOT * slot, (short) start);
        buffer.putShort(HEADER + SLOT * slot + 2, (short) length);
    }
}
