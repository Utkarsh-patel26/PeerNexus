package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.share.PrivateCipher;
import com.example.jtorrent.share.ShareReceiver;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The part of {@code peernexus get} that decrypts a private share and fetches a bad piece again. */
@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CliRepairLoopTest {

    private static final Path DONE = Path.of("received", "movie.mkv");

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final AtomicInteger decrypts = new AtomicInteger();
    private final AtomicInteger repairs = new AtomicInteger();
    private final AtomicInteger refetches = new AtomicInteger();

    private static PrivateCipher.AuthenticationException bad() {
        return new PrivateCipher.AuthenticationException("chunk 4 of file 1 was changed", 4, 1);
    }

    @Test
    void aShareThatDecryptsAtOnceIsNeitherRepairedNorFetchedAgain() throws Exception {
        Cli.Decrypted result = Cli.decryptWithRepair(() -> {
            decrypts.incrementAndGet();
            return DONE;
        }, failure -> {
            repairs.incrementAndGet();
            return true;
        }, () -> {
            refetches.incrementAndGet();
            return true;
        }, err);

        assertThat(result.outcome().path()).isEqualTo(DONE);
        assertThat(result.outcome().error()).isNull();
        assertThat(result.downloadIncomplete()).isFalse();
        assertThat(decrypts).hasValue(1);
        assertThat(repairs).hasValue(0);
        assertThat(refetches).hasValue(0);
    }

    @Test
    void aBadPieceIsFetchedAgainAndTheDecryptionThenSucceeds() throws Exception {
        Cli.Decrypted result = Cli.decryptWithRepair(() -> {
            if (decrypts.incrementAndGet() == 1) {
                throw bad();
            }
            return DONE;
        }, failure -> {
            repairs.incrementAndGet();
            return true;
        }, () -> {
            refetches.incrementAndGet();
            return true;
        }, err);

        assertThat(result.outcome().path()).isEqualTo(DONE);
        assertThat(result.downloadIncomplete()).isFalse();
        assertThat(decrypts).as("tried again after the repair").hasValue(2);
        assertThat(repairs).hasValue(1);
        assertThat(refetches).hasValue(1);
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).contains("fetching it again");
    }

    @Test
    void aShareThatStaysBadIsGivenUpAfterTheMostRepairsAndTheErrorIsReturned() throws Exception {
        Cli.Decrypted result = Cli.decryptWithRepair(() -> {
            decrypts.incrementAndGet();
            throw bad();
        }, failure -> {
            repairs.incrementAndGet();
            return true;
        }, () -> {
            refetches.incrementAndGet();
            return true;
        }, err);

        assertThat(result.outcome().path()).isNull();
        assertThat(result.outcome().error()).contains("chunk 4");
        assertThat(repairs).as("no more than the limit").hasValue(ShareReceiver.MAX_REPAIRS);
        assertThat(refetches).hasValue(ShareReceiver.MAX_REPAIRS);
        assertThat(decrypts).as("the first try and one after each repair").hasValue(ShareReceiver.MAX_REPAIRS + 1);
    }

    @Test
    void aFailureThatIsNotAPieceOnThisComputerIsReportedWithoutAnyRepair() throws Exception {
        Cli.Decrypted result = Cli.decryptWithRepair(() -> {
            decrypts.incrementAndGet();
            throw bad();
        }, failure -> {
            repairs.incrementAndGet();
            return false;
        }, () -> {
            refetches.incrementAndGet();
            return true;
        }, err);

        assertThat(result.outcome().error()).contains("chunk 4");
        assertThat(decrypts).hasValue(1);
        assertThat(repairs).hasValue(1);
        assertThat(refetches).hasValue(0);
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).doesNotContain("fetching it again");
    }

    @Test
    void whenTheFetchAgainDoesNotCompleteTheDownloadIsReportedIncomplete() throws Exception {
        Cli.Decrypted result = Cli.decryptWithRepair(() -> {
            decrypts.incrementAndGet();
            throw bad();
        }, failure -> true, () -> false, err);

        assertThat(result.downloadIncomplete()).isTrue();
        assertThat(result.outcome()).isNull();
        assertThat(decrypts).as("not decrypted again from a download that is not whole").hasValue(1);
    }

    @Test
    void anOrdinaryReadErrorIsReportedAndNothingIsRepaired() throws Exception {
        Cli.Decrypted result = Cli.decryptWithRepair(() -> {
            throw new IOException("the disk is full");
        }, failure -> {
            repairs.incrementAndGet();
            return true;
        }, () -> true, err);

        assertThat(result.outcome().error()).isEqualTo("the disk is full");
        assertThat(repairs).hasValue(0);
    }
}
