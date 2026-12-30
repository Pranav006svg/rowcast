// Breaks the SQL parser on purpose, to see if the tests notice.
// Usage, from the project folder: ./gradlew :experiments:sql:breakParser
import { tryMistakes } from "../mistakes.mjs";

const parser = "rowcast/sql/Parser.java";
const tokenizer = "rowcast/sql/Tokenizer.java";
const writer = "rowcast/sql/SqlWriter.java";
const error = "rowcast/sql/SqlException.java";

const andLoop = `while (accept("AND", OPERATOR)) left = binary(Operator.AND, left, not(), start);
        return left;`;
const andOrLoop = `while (true) {
            if (accept("AND", OPERATOR)) left = binary(Operator.AND, left, not(), start);
            else if (accept("OR", OPERATOR)) left = binary(Operator.OR, left, not(), start);
            else return left;
        }`;

const mistakes = [
  ["precedence: AND and OR hold equally tight", parser, andLoop, andOrLoop],
  ["precedence: the same, and the writer believes it too", parser, andLoop, andOrLoop,
    writer, "case OR -> OR;", "case OR -> AND;"],
  ["precedence: a - b - c becomes a - (b - c)", parser,
    "left = binary(Operator.SUBTRACT, left, product(), start);",
    "left = binary(Operator.SUBTRACT, left, sum(), start);"],
  ["precedence: NOT a = b becomes (NOT a) = b", parser,
    "Expression operand = not();", "Expression operand = primary();"],
  ["precedence: -a * b becomes -(a * b)", parser,
    "Expression operand = sign();", "Expression operand = product();"],
  ["precedence: BETWEEN takes a whole condition as its upper end", parser,
    "Expression high = sum();", "Expression high = or();"],
  ["tree: NOT BETWEEN loses its NOT", parser,
    "new Between(left, low, high, negated,", "new Between(left, low, high, false,"],
  ["tree: IS NULL and IS NOT NULL are mixed up", parser,
    "new IsNull(left, negated,", "new IsNull(left, !negated,"],
  ["tree: DESC is read and forgotten", parser,
    'boolean descending = !accept("ASC") && accept("DESC");',
    'boolean descending = !accept("ASC") && accept("DESC") && false;'],
  ["tree: the column list of an INSERT is forgotten", parser,
    "new Statement.Insert(table, columns, rows,", "new Statement.Insert(table, List.of(), rows,"],
  ["tree: the lowest whole number is refused", parser,
    'if (token.kind() == Kind.NUMBER) return number("-", start);', ""],
  ["tree: NOT NULL is read and forgotten", parser,
    "new NewColumn(name, type, notNull,", "new NewColumn(name, type, false,"],
  ["tree: the WHERE of a DELETE is forgotten", parser,
    "new Statement.Delete(table, where,", "new Statement.Delete(table, null,"],
  ["tree: only the last SET counts", parser,
    "assignments.add(node(", "assignments.clear();\n            assignments.add(node("],
  ["tree: LEFT JOIN is read as JOIN", parser, "new Join(left, table,", "new Join(false, table,"],
  ["tree: the short name of a table is forgotten", parser,
    "new TableUse(table, name,", "new TableUse(table, null,"],
  ["tree: only one join is read", parser,
    "joins.add(node(new Join(left, table, expression(), spanFrom(start))));",
    "joins.add(node(new Join(left, table, expression(), spanFrom(start))));\n            if (true) return joins;"],
  ["tree: the argument of a function is forgotten", parser,
    "new Call(function, argument,", "new Call(function, null,"],
  ["tree: a.* is read as *", parser,
    "new AllColumns(table, spanFrom(start))", "new AllColumns(null, spanFrom(start))"],
  ["errors: RIGHT is taken for a short name", parser,
    'case "RIGHT" -> "no RIGHT JOIN. Swap the two tables and write LEFT JOIN";', ""],
  ["errors: a misspelled WHERE is taken for a short name", parser,
    "if (shortName != null && previous == shortName) {", "if (false) {"],
  ["depth: functions inside functions have no limit", parser,
    "goDeeper();\n            argument = or();\n            nesting--;", "argument = or();"],
  ["end: words after the statement are ignored", parser, "parser.end();", ""],
  ["place: an operator starts at its left side, without the bracket", parser,
    "return node(new Binary(operator, left, right, spanFrom(start)));",
    "return node(new Binary(operator, left, right, spanFrom(left.span().start())));"],
  ["place: a missing part is shown after the spaces at the end", tokenizer,
    "new Span(endOfLast, endOfLast)", "new Span(at, at)"],
  ["depth: no limit for brackets", parser, "if (++nesting <= MAX_NESTING) return;", "if (true) return;"],
  ["depth: closed brackets still count", parser,
    "Expression inside = or();\n            nesting--;", "Expression inside = or();"],
  ["depth: every NOT still counts after its end", parser,
    "Expression operand = not();\n        nesting--;", "Expression operand = not();"],
  ["depth: no limit for long chains", parser, "if (place.depth > MAX_HEIGHT) {", "if (false) {"],
  ["errors: expected words are kept from earlier", parser, "expected.clear();", ""],
  ["errors: 1 < x < 5 is not explained", parser, "if (startsComparison()) {", "if (false) {"],
  ["errors: a tab moves the ^", error, "letter == '\\t' ? \"\\t\" : ", ""],
  ["errors: the ^ is one place too far right", error, '+ "^";', '+ " ^";'],
  ["errors: a Windows line end counts as two lines", error,
    "return c == '\\n' || (c == '\\r' && !windows);", "return c == '\\n' || c == '\\r';"],
  ["errors: half an emoji is sent back", "rowcast/sql/Letters.java", "if (half || ", "if ("],
  ["errors: a command to the terminal is sent back", "rowcast/sql/Letters.java",
    "!Character.isISOControl(letter)", "true"],
  ["errors: the words repeat a command to the terminal", error,
    "Letters.shown(problem)", "problem"],
  ["errors: swapped letters are not recognised", "rowcast/sql/Spelling.java",
    "if (swapped) least", "if (false) least"],
  ["tokens: '' ends the text", tokenizer,
    "if (at == sql.length() || sql.charAt(at) != quote) return", "if (true) return"],
  ["tokens: 5--3 starts a comment", tokenizer,
    "&& (at + 2 == sql.length() || isSpace(sql.charAt(at + 2)))", ""],
  ["tokens: keywords only in capitals", tokenizer,
    "String capitals = capitals(word);", "String capitals = word;"],
  ["tokens: foreign letters turn into keywords", tokenizer,
    "String capitals = capitals(word);", "String capitals = word.toUpperCase();"],
  ["tokens: the text '(' is taken for a bracket", "rowcast/sql/Token.java",
    "(kind == Kind.KEYWORD || kind == Kind.SYMBOL) &&", ""],
  ["tokens: numbers of any length", tokenizer, "if (at - start > MAX_DIGITS) {", "if (false) {"],
  ["writer: a - (b - c) loses its brackets", writer,
    "append(out, binary.right(), level + 1);", "append(out, binary.right(), level);"],
  ["writer: -(5) loses its brackets", writer, "operand instanceof Literal && level", "operand instanceof Column && level"],
];

await tryMistakes({
  out: "experiments/sql/build/broken",
  testClasses: ["rowcast.sql.ParserTest"],
  libraries: process.argv[2],
  mistakes,
});
