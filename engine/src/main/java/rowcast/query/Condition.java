package rowcast.query;

/** One of the conditions that WHERE joins with AND, and how it was written. */
record Condition(Formula formula, String text) {}
