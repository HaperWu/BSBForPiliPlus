import io.github.haperwu.bsbforpiliplus.MediaIds;

/**
 * Plain JVM test for {@link MediaIds#parseCid(String)} (no Android runtime needed).
 *
 * <pre>
 *   javac -d /tmp/mid app/src/main/java/io/github/haperwu/bsbforpiliplus/MediaIds.java \
 *         tools/MediaIdsTest.java
 *   java -cp /tmp/mid MediaIdsTest
 * </pre>
 */
public final class MediaIdsTest {

    private static int failures;

    public static void main(String[] args) {
        // PiliPlus double-prefixed ids: cid + cid + 1..4 random digits.
        expect(137649199L, "137649199" + "1376491994532");
        expect(137649199L, "137649199" + "137649199" + "7");
        expect(32175295832L, "32175295832" + "32175295832" + "9998");
        expect(80433022L, "80433022" + "80433022" + "42");
        expect(1234567L, "1234567" + "1234567" + "5");

        // Plain numeric ids.
        expect(137649199L, "137649199");
        expect(991238471L, "991238471");

        // Junk.
        expect(0L, null);
        expect(0L, "");
        expect(0L, "BV1GJ411x7h7");
        expect(0L, "123456789012345678901234567890");

        if (failures == 0) {
            System.out.println("MediaIdsTest: all assertions passed");
        } else {
            System.out.println("MediaIdsTest: " + failures + " failure(s)");
            System.exit(1);
        }
    }

    private static void expect(long expected, String mediaId) {
        long actual = MediaIds.parseCid(mediaId);
        if (actual != expected) {
            failures++;
            System.out.println("FAIL parseCid(\"" + mediaId + "\") = " + actual + ", expected " + expected);
        }
    }
}
