package rowcast.sql;

import java.util.Collection;

/** Finds the keyword or name that a misspelled word was probably meant to be. */
public final class Spelling {
    private Spelling() {}

    /** The name that is closest to this one, or null if none is close. For tables and columns. */
    public static String closestName(String word, Collection<String> names) {
        String best = null;
        int fewest = Integer.MAX_VALUE;
        for (String name : names) {
            int mistakes = mistakes(Tokenizer.capitals(word), Tokenizer.capitals(name));
            // In a short name, one wrong letter is already a different name.
            int allowed = name.length() > 4 ? 2 : name.length() > 2 ? 1 : 0;
            if (mistakes > allowed || mistakes >= fewest) continue;
            best = name;
            fewest = mistakes;
        }
        return best;
    }

    /** Only looks at words that would have been right in this place. Null if none is close. */
    static String closest(Token found, String sql, Collection<String> possible) {
        boolean bareName =
                found.kind() == Token.Kind.NAME && sql.charAt(found.span().start()) != '"';
        if (!bareName) return null;
        String word = Tokenizer.capitals(found.value());
        String best = null;
        int bestScore = Integer.MAX_VALUE;
        for (String candidate : possible) {
            if (!Tokenizer.KEYWORDS.contains(candidate) && !isType(candidate)) continue;
            int mistakes = mistakes(word, candidate);
            boolean sameStart = word.charAt(0) == candidate.charAt(0);
            if (mistakes > (candidate.length() > 4 ? 2 : 1)) continue;
            // Nearly every short word is one letter away from IN or OR. AS is not meant to be IS.
            boolean swapped = word.charAt(word.length() - 1) == candidate.charAt(0);
            if (candidate.length() == 2 && (word.length() != 2 || !(sameStart || swapped)))
                continue;
            // If two are equally close, the one with the same first letter wins.
            int score = 2 * mistakes + (sameStart ? 0 : 1);
            if (score < bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private static boolean isType(String word) {
        for (var type : SyntaxNode.ColumnType.values()) if (type.name().equals(word)) return true;
        return false;
    }

    /**
     * How many letters were added, left out, changed, or swapped with the next one. FORM is one
     * mistake away from FROM.
     */
    static int mistakes(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 2) return 3; // Far enough, and it can be long.
        int[][] cost = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            for (int j = 0; j <= b.length(); j++) {
                if (i == 0 || j == 0) {
                    cost[i][j] = i + j;
                    continue;
                }
                int change = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int least = Math.min(cost[i - 1][j] + 1, cost[i][j - 1] + 1);
                least = Math.min(least, cost[i - 1][j - 1] + change);
                boolean swapped =
                        i > 1
                                && j > 1
                                && a.charAt(i - 1) == b.charAt(j - 2)
                                && a.charAt(i - 2) == b.charAt(j - 1);
                if (swapped) least = Math.min(least, cost[i - 2][j - 2] + 1);
                cost[i][j] = least;
            }
        }
        return cost[a.length()][b.length()];
    }
}
