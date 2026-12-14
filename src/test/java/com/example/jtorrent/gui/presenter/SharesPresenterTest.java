package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.share.ShareInfo;
import com.example.jtorrent.share.ShareStatus;
import com.example.jtorrent.share.ShareTerms;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class SharesPresenterTest {

    private static ShareInfo info(ShareStatus status, List<ShareInfo.Peer> peers, boolean safe, ShareTerms terms) {
        return new ShareInfo("ab".repeat(20), "report.pdf", "/data/report.pdf", status, 2048, peers, 0, 0,
                safe ? 1 : 0, 1, 0, safe, terms, false);
    }

    @Test
    void aServedShareShowsConnectedAndFinishedCountsAndItsLimits() {
        ShareInfo shared = info(ShareStatus.SHARING, List.of(new ShareInfo.Peer("203.0.113.5:6881", "relay", 0, 40)),
                false, new ShareTerms(Instant.parse("2031-01-01T00:00:00Z"), 3));

        assertThat(SharesPresenter.line(shared)).contains("report.pdf", "Sharing", "1 connected, 1 finished")
                .contains("until 2031-01-01T00:00:00Z").contains("stops after 3 copies");
    }

    @Test
    void theDetailsNameHowEachRecipientIsReachedAndWhetherTheSenderMayLeave() {
        ShareInfo waiting = info(ShareStatus.SHARING,
                List.of(new ShareInfo.Peer("203.0.113.5:6881", "punched", 0, 40)), false, ShareTerms.NONE);
        ShareInfo safe = info(ShareStatus.SHARING, List.of(), true, ShareTerms.NONE);
        ShareInfo nobody = info(ShareStatus.SHARING, List.of(), false, ShareTerms.NONE);

        assertThat(SharesPresenter.details(waiting)).contains("203.0.113.5:6881 via punched - 40%",
                "Stay online: nobody holds a whole copy yet");
        assertThat(SharesPresenter.details(safe)).contains("Safe to go offline: someone already holds a whole copy");
        assertThat(SharesPresenter.details(nobody)).contains("Keep this running until someone has finished");
    }

    @Test
    void pauseAppliesToServedSharesAndResumeToPausedOrExpiredButNeverToAChangedOne() {
        assertThat(SharesPresenter.canPause(info(ShareStatus.SHARING, List.of(), false, ShareTerms.NONE))).isTrue();
        assertThat(SharesPresenter.canPause(info(ShareStatus.PAUSED, List.of(), false, ShareTerms.NONE))).isFalse();
        assertThat(SharesPresenter.canResume(info(ShareStatus.PAUSED, List.of(), false, ShareTerms.NONE))).isTrue();
        assertThat(SharesPresenter.canResume(info(ShareStatus.EXPIRED, List.of(), false, ShareTerms.NONE))).isTrue();
        assertThat(SharesPresenter.canResume(info(ShareStatus.CONTENT_CHANGED, List.of(), false, ShareTerms.NONE)))
                .isFalse();
        assertThat(SharesPresenter.details(info(ShareStatus.CONTENT_CHANGED, List.of(), false, ShareTerms.NONE)))
                .anyMatch(line -> line.contains("Share it again"));
    }

    @Test
    void theLimitsChosenInTheWindowBecomeTheShareTerms() {
        java.time.Clock clock = java.time.Clock.fixed(java.time.Instant.parse("2031-01-01T00:00:00Z"),
                java.time.ZoneOffset.UTC);

        assertThat(SharesPresenter.terms("No expiry", 0, clock)).isEqualTo(ShareTerms.NONE);
        assertThat(SharesPresenter.terms("1 hour", 0, clock).expiresAt()).isEqualTo(java.time.Instant.parse("2031-01-01T01:00:00Z"));
        assertThat(SharesPresenter.terms("1 day", 3, clock)).isEqualTo(
                new ShareTerms(java.time.Instant.parse("2031-01-02T00:00:00Z"), 3));
        assertThat(SharesPresenter.terms("7 days", 0, clock).expiresAt()).isEqualTo(java.time.Instant.parse("2031-01-08T00:00:00Z"));
        assertThat(SharesPresenter.terms("30 days", 1, clock).expiresAt()).isEqualTo(java.time.Instant.parse("2031-01-31T00:00:00Z"));
        assertThat(SharesPresenter.terms("No expiry", 5, clock)).isEqualTo(new ShareTerms(null, 5));
        assertThat(SharesPresenter.EXPIRY_CHOICES).containsExactly("No expiry", "1 hour", "1 day", "7 days", "30 days");
    }

    @Test
    void nonsenseLimitsAreRefusedWithAMessage() {
        java.time.Clock clock = java.time.Clock.systemUTC();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SharesPresenter.terms("next year", 0, clock))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("next year");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SharesPresenter.terms("1 day", -1, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
