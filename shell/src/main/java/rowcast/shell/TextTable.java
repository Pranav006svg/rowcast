package rowcast.shell;

import java.util.ArrayList;
import java.util.List;
import rowcast.query.Result;
import rowcast.row.Value;
import rowcast.sql.Letters;
import rowcast.sql.SyntaxNode.ColumnType;

/** Draws rows as a table of plain characters, numbers to the right and everything else left. */
final class TextTable {
    private static final int WIDEST = 60;

    private TextTable() {}

    static List<String> lines(Result.Rows result) {
        int columns = result.columns().size();
        var cells = new ArrayList<List<String>>();
        cells.add(result.columns().stream().map(TextTable::shown).toList());
        for (List<Value> row : result.rows()) {
            cells.add(row.stream().map(value -> shown(text(value))).toList());
        }
        var widths = new int[columns];
        for (List<String> row : cells) {
            for (int i = 0; i < columns; i++) {
                widths[i] = Math.max(widths[i], Letters.width(row.get(i)));
            }
        }
        var border = new StringBuilder("+");
        for (int width : widths) border.append("-".repeat(width + 2)).append("+");

        var lines = new ArrayList<String>();
        lines.add(border.toString());
        for (int r = 0; r < cells.size(); r++) {
            var line = new StringBuilder("|");
            for (int i = 0; i < columns; i++) {
                String cell = cells.get(r).get(i);
                String space = " ".repeat(widths[i] - Letters.width(cell));
                ColumnType type = result.types().get(i);
                boolean number = type == ColumnType.INTEGER || type == ColumnType.DECIMAL;
                line.append(' ').append(number ? space + cell : cell + space).append(" |");
            }
            lines.add(line.toString());
            if (r == 0) lines.add(border.toString());
        }
        lines.add(border.toString());
        return lines;
    }

    /** As people read it, so a text has no quotes. */
    private static String text(Value value) {
        return switch (value) {
            case Value.Null none -> "NULL";
            case Value.Int(long number) -> Long.toString(number);
            case Value.Decimal(var number) -> number.toPlainString();
            case Value.Text(String text) -> text;
            case Value.Bool(boolean yes) -> yes ? "TRUE" : "FALSE";
            case Value.Date(var day) -> day.toString();
        };
    }

    /** One line, without characters that would move the cursor, and not endlessly long. */
    private static String shown(String text) {
        var out = new StringBuilder();
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int letter = text.codePointAt(i);
            i += Character.charCount(letter);
            boolean fits = Letters.canBeShown(letter) && letter != '\t';
            out.appendCodePoint(fits ? letter : ' ');
            width += Letters.width(letter);
            if (width >= WIDEST && i < text.length()) return out.append("...").toString();
        }
        return out.toString();
    }
}
