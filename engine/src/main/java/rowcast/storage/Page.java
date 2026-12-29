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
 * byte 22  what the page is for, see {@link PageType}
 * byte 23  level: how far a tree node is above the leaves
 * byte 24  owner: the first page of its table, or the root of its tree
 * byte 28  next page: of the table, along the leaves of a tree, or in the list of free pages
 * byte 32  link: the last page, in the first page of a table; the leftmost child, in a tree node;
 *          the first page of the catalog, in page 0
 * byte 36  slots: start and length of each row, two bytes each; start 0 means an empty slot
 * </pre>
 *
 * <p>Page 0 describes the file and nothing points to it, so 0 in the last three means "none".
 */
public final class Page {
    /** The largest row that fits in an empty page, next to its slot. */
    public static final int MAX_ROW = Storage.PAGE_SIZE - Page.HEADER - Page.SLOT;

    /** Bytes for rows and their slots together. */
    public static final int CAPACITY = Storage.PAGE_SIZE - Page.HEADER;

    /** What a row costs besides its own bytes. */
    public static final int SLOT = 4;

    private static final int HEADER = 36;

    private static final int CHECKSUM = 0;
    private static final int NUMBER = 4;
    private static final int SLOT_COUNT = 16;
    private static final int ROWS_START = 18;
    private static final int LEFT_BEHIND = 20;
    private static final int TYPE = 22;
    private static final int LEVEL = 23;
    private static final int OWNER = 24;
    private static final int NEXT = 28;
    private static final int LINK = 32;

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

    /** Empties the page and gives it a new purpose. It keeps its number and log position. */
    void reuse(PageType type, int owner) {
        clear();
        buffer.put(TYPE, (byte) type.ordinal());
        buffer.putInt(OWNER, owner);
        setLevel(0);
        setNext(0);
        setLink(0);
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

    public PageType type() {
        return PageType.of(buffer.get(TYPE));
    }

    public int owner() {
        return buffer.getInt(OWNER);
    }

    public int level() {
        return buffer.get(LEVEL);
    }

    public void setLevel(int level) {
        buffer.put(LEVEL, (byte) level);
    }

    public int next() {
        return buffer.getInt(NEXT);
    }

    public void setNext(int page) {
        buffer.putInt(NEXT, page);
    }

    public int link() {
        return buffer.getInt(LINK);
    }

    public void setLink(int page) {
        buffer.putInt(LINK, page);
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
        checkSize(row);
        int slot = firstEmptySlot();
        boolean newSlot = slot == slotCount();
        if (!makeRoom(row.length + (newSlot ? SLOT : 0))) return -1;
        if (newSlot) buffer.putShort(SLOT_COUNT, (short) (slot + 1));
        place(slot, row);
        return slot;
    }

    /**
     * Stores a row in this slot and moves the slots from there on up by one. For pages that keep
     * their rows sorted, where nothing outside the page may remember a slot number. Returns false
     * if there is not enough space.
     */
    public boolean insertAt(int slot, byte[] row) {
        checkSize(row);
        int count = slotCount();
        if (slot < 0 || slot > count) throw new IllegalArgumentException("no place " + slot);
        if (!makeRoom(row.length + SLOT)) return false;
        int from = HEADER + SLOT * slot;
        System.arraycopy(bytes, from, bytes, from + SLOT, SLOT * (count - slot));
        buffer.putShort(SLOT_COUNT, (short) (count + 1));
        place(slot, row);
        return true;
    }

    /** Removes a row and its slot, and moves the slots after it down by one. */
    public void removeAt(int slot) {
        remove(slot);
        int count = slotCount();
        int from = HEADER + SLOT * slot;
        System.arraycopy(bytes, from + SLOT, bytes, from, SLOT * (count - slot - 1));
        buffer.putShort(SLOT_COUNT, (short) (count - 1));
    }

    /** Removes all rows and slots. The rest of the header stays. */
    public void clear() {
        buffer.putShort(SLOT_COUNT, (short) 0);
        buffer.putShort(ROWS_START, (short) Storage.PAGE_SIZE);
        buffer.putShort(LEFT_BEHIND, (short) 0);
    }

    private static void checkSize(byte[] row) {
        if (row.length == 0) throw new IllegalArgumentException("a row cannot be empty");
        if (row.length > MAX_ROW) throw new RowTooLargeException(row.length);
    }

    private boolean makeRoom(int needed) {
        if (needed > freeSpace()) return false;
        if (needed > gap()) closeGaps();
        return true;
    }

    private void place(int slot, byte[] row) {
        int start = rowsStart() - row.length;
        System.arraycopy(row, 0, bytes, start, row.length);
        buffer.putShort(ROWS_START, (short) start);
        setSlot(slot, start, row.length);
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
