package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.share.ShareLink;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

class AddLinkPresenterTest {

    private final AddLinkPresenter presenter = new AddLinkPresenter();

    private static String shareLink() {
        return ShareLink.of(new byte[20], new byte[32], List.<URI>of(), List.of("127.0.0.1:6881"), "a.bin", 5, null)
                .toPeerNexusUri();
    }

    @Test
    void nothingTypedIsNotAnError() {
        assertThat(presenter.check("   ").status()).isEqualTo(AddLinkPresenter.Status.EMPTY);
        assertThat(presenter.check(null).status()).isEqualTo(AddLinkPresenter.Status.EMPTY);
    }

    @Test
    void aShareLinkIsAcceptedWithSurroundingSpaceRemoved() {
        AddLinkPresenter.Result result = presenter.check("  " + shareLink() + "\n");

        assertThat(result.status()).isEqualTo(AddLinkPresenter.Status.ACCEPTED);
        assertThat(result.link()).isEqualTo(shareLink());
    }

    @Test
    void anOrdinaryMagnetLinkIsStillAccepted() {
        String magnet = "magnet:?xt=urn:btih:" + "ab".repeat(20) + "&tr=udp%3A%2F%2Ftracker.example%3A80";

        AddLinkPresenter.Result result = presenter.check(magnet);

        assertThat(result.status()).isEqualTo(AddLinkPresenter.Status.ACCEPTED);
        assertThat(result.link()).as("trackers are kept, so it is not rewritten").isEqualTo(magnet);
    }

    @Test
    void aBrokenShareLinkIsRejectedWithTheReasonInsteadOfBeingIgnored() {
        AddLinkPresenter.Result result = presenter.check("peernexus://s/short?n=x");

        assertThat(result.status()).isEqualTo(AddLinkPresenter.Status.REJECTED);
        assertThat(result.message()).contains("info hash");
    }

    @Test
    void textThatIsNoLinkAtAllIsRejectedWithAHint() {
        AddLinkPresenter.Result result = presenter.check("hello world");

        assertThat(result.status()).isEqualTo(AddLinkPresenter.Status.REJECTED);
        assertThat(result.message()).contains("peernexus://");
    }
}
