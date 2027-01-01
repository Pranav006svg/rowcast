// Breaks joins and groups on purpose, to see if the tests notice.
// Usage, from the project folder: ./gradlew :experiments:sql:breakJoins
import { tryMistakes } from "../mistakes.mjs";

const query = (name) => `rowcast/query/${name}.java`;
const join = query("Join");
const joins = query("Joins");
const hash = query("HashJoin");
const index = query("IndexScan");
const scope = query("Scope");
const values = query("Values");
const group = query("Group");
const grouping = query("Grouping");
const tally = query("Tally");
const planner = query("Planner");
const binder = query("Binder");

const mistakes = [
  ["join: LEFT JOIN drops rows without a partner", join, "if (keepsLeft) return together(alone, nulls);", ""],
  ["join: a normal join keeps rows without a partner", join, "if (keepsLeft) return", "if (true) return"],
  ["join: LEFT JOIN gives an extra row of nulls after partners", join, "if (matched) continue;", ""],
  ["join: matched is kept from the row before", join, "matched = false;", ""],
  ["join: only the first partner is found", join,
    "matched = true;\n                return both;", "matched = true;\n                leftRow = null;\n                return both;"],
  ["join: the rest of ON is not tested", join, "if (!passes(rest, both)) continue;", ""],
  ["join: the tables change sides", join,
    "both.addAll(left);\n        both.addAll(right);", "both.addAll(right);\n        both.addAll(left);"],
  ["loop: the right table is read only once", query("NestedLoopJoin"), "if (started) right.restart();", ""],
  ["hash: NULL fits NULL", hash, "if (value instanceof Value.Null) return null;", ""],
  ["hash: 2 and 2.0 are different", hash, "key.add(Values.sameForEqual(value));", "key.add(value);"],
  ["hash: only the last row with a key is kept", hash, "same.add(row);", "same.clear();\n                same.add(row);"],
  ["hash: only the first of several columns counts", hash,
    "key.add(Values.sameForEqual(value));", "if (key.isEmpty()) key.add(Values.sameForEqual(value));"],
  ["index: NULL finds the nulls", index, "if (value instanceof Value.Null) return null;", ""],
  ["index: the end of one search ends all others", index, "        begin();\n        if (trace().on()) {", "        if (trace().on()) {"],
  ["index: deleted rows come back", index, "if (row.deletedBy() == 0) return row.values();", "return row.values();"],
  ["index: 2.5 finds the integer 2", index, "number.longValueExact()", "number.longValue()"],
  ["choice: any comparison is taken for =", joins, "if (operator != Operator.EQUAL) continue;", ""],
  ["choice: an error in ON can be hidden", joins, "if (formula.canFail()) break;", ""],
  ["choice: both columns may be in one table", joins, "if (left >= firstRight || right < firstRight) continue;", "if (right < firstRight) continue;"],
  ["choice: the other conditions of ON are forgotten", joins,
    "if (used.stream().noneMatch(equal -> equal.condition == number)) rest.add(on.get(i));", ""],
  ["choice: what was asked for is ignored", joins, "asked == JoinMethod.NESTED_LOOP", "false"],
  ["choice: the rule never takes a hash table", joins, "equals.isEmpty() ? JoinMethod.NESTED_LOOP : JoinMethod.HASH", "JoinMethod.NESTED_LOOP"],
  ["names: an unclear column takes the first table", scope, "if (found.size() == 1) {", "if (!found.isEmpty()) {"],
  ["names: ON sees tables that are joined later", planner, "scope.upTo(i + 2)", "scope.upTo(scope.uses().size())"],
  ["names: the old name of a renamed table still works", scope,
    "String name = use.shortName() == null ? table.name() : use.shortName().text();", "String name = table.name();"],
  ["where: forgotten after a join", planner, "if (!conditions.isEmpty()) top = new Filter(top, Kind.FILTER, conditions, plan);", ""],
  ["group: each NULL is a group of its own", group,
    "Members group = groups.get(same);", "Members group = same.contains(Value.NULL) ? null : groups.get(same);\n        if (group == null && same.contains(Value.NULL)) same = List.of(new Value.Int(groups.size()), new Value.Text(\"?\"));"],
  ["group: rows with a NULL key are left out", group,
    "Members group = groups.get(same);", "if (same.contains(Value.NULL)) return;\n        Members group = groups.get(same);"],
  ["group: 1.5 and 1.50 are two groups", group, "shown.stream().map(Values::sameForEqual).toList()", "List.copyOf(shown)"],
  ["group: an empty table without GROUP BY gives no row", group, "if (keys.isEmpty()) groups.put(List.of(), newGroup(List.of()));", ""],
  ["group: an empty table with GROUP BY gives a row", group, "if (keys.isEmpty()) groups.put(List.of(), newGroup(List.of()));",
    "groups.put(List.of(), newGroup(java.util.Collections.nCopies(keys.size(), Value.NULL)));"],
  ["group: the first of 1.50 and 1.5 is shown", group,
    "Values.shorter(group.keys.get(i), shown.get(i))", "group.keys.get(i)"],
  ["group: COUNT(column) counts nulls", group, "group.tallies.get(i).add(argument.of(row));",
    "if (argument.of(row) instanceof Value.Null && aggregates.get(i).function() == rowcast.sql.Expression.Function.COUNT) group.tallies.get(i).addRow();\n            else group.tallies.get(i).add(argument.of(row));"],
  ["group: all functions give what the first gives", grouping,
    "if (same) return new Formula.Field(keys.size() + i", "if (true) return new Formula.Field(keys.size() + i"],
  ["group: a column that is not grouped is allowed", binder,
    "if (grouping != null) throw notGrouped(column, column.name());", ""],
  ["group: * may show columns that are not grouped", planner,
    "if (field == null) throw binder.notGrouped(all, column.name());", "if (field == null) field = new Formula.Field(0, column.type());"],
  ["group: HAVING is forgotten", planner, "if (!having.isEmpty()) top = new Filter(top, Kind.HAVING, having, plan);", ""],
  ["functions: the sum of nothing is 0", tally, "case SUM -> count == 0 ? Value.NULL : sum();", "case SUM -> sum();"],
  ["functions: AVG divides by all rows, also nulls", tally, "if (value instanceof Value.Null) return;", "if (value instanceof Value.Null) {\n            if (aggregate.function() == rowcast.sql.Expression.Function.AVG && count > 0) count++;\n            return;\n        }"],
  ["functions: a sum that is too large starts again from below", tally,
    "if (tooLarge) large = large.add(BigInteger.valueOf(small));\n        small = tooLarge ? number : sum;", "small = sum;"],
  ["functions: a sum that is too large is cut off", tally, "if (sum.bitLength() < Long.SIZE) return", "if (true) return"],
  ["functions: MIN gives the highest", tally, "case MIN -> choose(value, -1);", "case MIN -> choose(value, 1);"],
  ["functions: MAX keeps the first", tally, "if (order == wanted) best = value;", "if (best == null) best = value;"],
  ["functions: MAX shows the first of 1.50 and 1.5", tally, "else if (order == 0) best = Values.shorter(best, value);", ""],
  ["functions: sums of decimals forget the integers' part", tally,
    "return integers.signum() == 0 ? decimals : decimals.add(integers);", "return decimals;"],
  ["functions: allowed in WHERE", binder,
    "case Expression.Call call -> throw error(call, noFunctionHere(call));", "case Expression.Call call -> new Formula.Constant(Value.NULL, null);"],
  ["parts: a name from AS is marked where it was given", planner, "having = inside(select.having(), having);", ""],
  ["parts: a group forgets its functions", grouping, "written.add(call.span());", ""],
  ["parts: the index forgets the condition it answers", index, "List.of(use.span(), condition.span())", "List.of(use.span())"],
  ["parts: a join adds the wrong table", join, "parts.right.table().name()", "null"],
  ["parts: not in the order of the SQL", query("About"), ".sorted(Comparator.comparingInt(Span::start))", ""],
  ["memory: 2.00 is not shortened", values, "BigDecimal shortest = number.stripTrailingZeros();", "BigDecimal shortest = number;"],
];

await tryMistakes({
  out: "experiments/sql/build/broken-joins",
  testClasses: ["rowcast.query.JoinTest", "rowcast.query.GroupTest", "rowcast.query.StepPartsTest", "rowcast.query.JoinSqliteTest"],
  libraries: process.argv[2],
  mistakes,
});
