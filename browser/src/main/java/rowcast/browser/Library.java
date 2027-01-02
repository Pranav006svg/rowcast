package rowcast.browser;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import rowcast.query.Database;
import rowcast.query.JoinMethod;

/**
 * The library that every visitor of the site gets, and the queries that are offered for it.
 *
 * <p>The people, the loans and most books are made up, from a fixed seed, so every copy is the
 * same. Science books are lent more often and come back later than others.
 */
final class Library {
    private static final long SEED = 20270101;
    private static final int MEMBERS = 1_200;
    private static final int LOANS = 400;

    /**
     * A query with a short name and what it asks in plain English. The method is the way to join,
     * or null for the usual rule.
     */
    record Example(String id, String name, String question, JoinMethod method, String sql) {}

    static final List<Example> EXAMPLES =
            List.of(
                    new Example(
                            "science-books-out",
                            "Science books out",
                            "Which science books are still out, who has them, and when were they"
                                    + " due?",
                            JoinMethod.INDEX,
                            """
                            SELECT m.name, b.title, l.due
                            FROM loans l
                            JOIN members m ON m.id = l.member
                            JOIN books b ON b.code = l.book
                            WHERE l.returned IS NULL
                              AND b.topic = 'Science'
                            ORDER BY l.due
                            LIMIT 8\
                            """),
                    new Example(
                            "one-member",
                            "One member",
                            "Who is member 788, and when did they join?",
                            null,
                            """
                            SELECT name, joined
                            FROM members
                            WHERE id = 788\
                            """),
                    new Example(
                            "popular-topics",
                            "Popular topics",
                            "Which topics were borrowed more than 40 times?",
                            null,
                            """
                            SELECT b.topic, COUNT(*) AS times
                            FROM loans l
                            JOIN books b ON b.code = l.book
                            GROUP BY b.topic
                            HAVING COUNT(*) > 40
                            ORDER BY times DESC\
                            """),
                    new Example(
                            "who-borrowed-cosmos",
                            "Cosmos readers",
                            "Who has borrowed Cosmos, and when was it due?",
                            JoinMethod.INDEX,
                            """
                            SELECT m.name, l.due
                            FROM books b
                            JOIN loans l ON l.book = b.code
                            JOIN members m ON m.id = l.member
                            WHERE b.title = 'Cosmos'
                            ORDER BY l.due\
                            """),
                    new Example(
                            "never-borrowed",
                            "Never borrowed",
                            "Which books has nobody borrowed?",
                            JoinMethod.NESTED_LOOP,
                            """
                            SELECT b.code, b.title
                            FROM books b
                            LEFT JOIN loans l ON l.book = b.code
                            WHERE l.id IS NULL\
                            """),
                    new Example(
                            "out-in-chennai",
                            "Out in Chennai",
                            "Which books lent in Chennai are still out, who wrote them, and who"
                                    + " has them?",
                            null,
                            """
                            SELECT b.title, a.name AS author, m.name, r.name AS branch
                            FROM loans l
                            JOIN members m ON m.id = l.member
                            JOIN books b ON b.code = l.book
                            JOIN authors a ON a.id = b.author
                            JOIN branches r ON r.id = l.branch
                            JOIN cities c ON c.id = r.city
                            WHERE l.returned IS NULL
                              AND c.name = 'Chennai'
                            ORDER BY b.title
                            LIMIT 10\
                            """));

    private static final String[] FIRST = {
        "Asha", "Bala", "Charu", "Dev", "Esha", "Farid", "Gita", "Hari", "Isha", "Jai", "Kavya",
        "Latha", "Mohan", "Nila", "Omar", "Priya", "Ravi", "Sana", "Tara", "Uma", "Vikram", "Zoya"
    };
    private static final String[] LAST = {
        "Rao", "Iyer", "Khan", "Das", "Nair", "Bose", "Shah", "Reddy", "Joshi", "Menon", "Gill"
    };
    private static final String[] TOPICS = {
        "Science", "History", "Fiction", "Poetry", "Travel", "Art", "Cooking", "Music"
    };
    private static final String[] SCIENCE = {
        "Cosmos",
        "The Selfish Gene",
        "Silent Spring",
        "Chaos",
        "The Double Helix",
        "On the Origin of Species",
        "A Brief History of Time",
        "The Periodic Table",
        "Relativity",
        "The Sixth Extinction"
    };

    private static final String[] SCIENCE_AUTHORS = {
        "Carl Sagan",
        "Richard Dawkins",
        "Rachel Carson",
        "James Gleick",
        "James Watson",
        "Charles Darwin",
        "Stephen Hawking",
        "Primo Levi",
        "Albert Einstein",
        "Elizabeth Kolbert"
    };
    private static final String[] CITIES = {"Chennai", "Delhi", "Mumbai"};
    private static final String[] BRANCHES = {"Lake Road", "Station", "Old Town", "Hill", "Port"};

    private Library() {}

    /** Makes the tables and their rows. */
    static void fill(Database database) {
        var dice = new Dice(SEED);
        database.run("CREATE TABLE members (id INT PRIMARY KEY, name TEXT NOT NULL, joined DATE)");
        database.run(
                "CREATE TABLE books (code TEXT NOT NULL, title TEXT NOT NULL, topic TEXT,"
                        + " author INT)");
        database.run("CREATE TABLE authors (id INT PRIMARY KEY, name TEXT NOT NULL)");
        database.run("CREATE TABLE cities (id INT PRIMARY KEY, name TEXT NOT NULL)");
        database.run("CREATE TABLE branches (id INT PRIMARY KEY, name TEXT NOT NULL, city INT)");
        database.run(
                "CREATE TABLE loans (id INT PRIMARY KEY, member INT, book TEXT, branch INT,"
                        + " due DATE,"
                        + " returned DATE)");

        var members = new ArrayList<String>();
        for (int id = 1; id <= MEMBERS; id++) {
            String name = pick(FIRST, dice) + " " + pick(LAST, dice);
            LocalDate joined = LocalDate.of(2020, 1, 1).plusDays(dice.below(2_000));
            members.add("(%d, '%s', '%s')".formatted(id, name, joined));
        }
        insert(database, "members", members);

        var books = new ArrayList<String>();
        for (int i = 0; i < TOPICS.length * SCIENCE.length; i++) {
            String topic = TOPICS[i % TOPICS.length];
            int number = i / TOPICS.length;
            String title = i % TOPICS.length == 0 ? SCIENCE[number] : topic + " " + (number + 1);
            int author = i % TOPICS.length == 0 ? number + 1 : 11 + dice.below(20);
            books.add("('B%02d', '%s', '%s', %d)".formatted(i + 1, title, topic, author));
        }
        insert(database, "books", books);

        var authors = new ArrayList<String>();
        for (int id = 1; id <= 30; id++) {
            String name =
                    id <= SCIENCE_AUTHORS.length
                            ? SCIENCE_AUTHORS[id - 1]
                            : pick(FIRST, dice) + " " + pick(LAST, dice);
            authors.add("(%d, '%s')".formatted(id, name));
        }
        insert(database, "authors", authors);
        for (int i = 0; i < CITIES.length; i++) {
            database.run("INSERT INTO cities VALUES (%d, '%s')".formatted(i + 1, CITIES[i]));
        }
        for (int i = 0; i < BRANCHES.length; i++) {
            int city = 1 + i % CITIES.length;
            database.run(
                    "INSERT INTO branches VALUES (%d, '%s', %d)"
                            .formatted(i + 1, BRANCHES[i], city));
        }

        var loans = new ArrayList<String>();
        for (int id = 1; id <= LOANS; id++) {
            boolean science = dice.below(100) < 30;
            int book = dice.below(SCIENCE.length) * TOPICS.length;
            if (!science) book += 1 + dice.below(TOPICS.length - 1);
            LocalDate due = LocalDate.of(2026, 9, 1).plusDays(dice.below(120));
            boolean out = dice.below(100) < (science ? 40 : 15);
            String returned = out ? "NULL" : "'" + due.minusDays(dice.below(12)) + "'";
            loans.add(
                    "(%d, %d, 'B%02d', %d, '%s', %s)"
                            .formatted(
                                    id,
                                    1 + dice.below(MEMBERS),
                                    book + 1,
                                    1 + dice.below(BRANCHES.length),
                                    due,
                                    returned));
        }
        insert(database, "loans", loans);
        database.run("CREATE INDEX loans_by_book ON loans (book)");
    }

    private static String pick(String[] words, Dice dice) {
        return words[dice.below(words.length)];
    }

    private static void insert(Database database, String table, List<String> rows) {
        for (int i = 0; i < rows.size(); i += 100) {
            List<String> some = rows.subList(i, Math.min(i + 100, rows.size()));
            database.run("INSERT INTO " + table + " VALUES " + String.join(", ", some));
        }
    }
}
