package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.gui.presenter.IdentityPresenter.Status;
import com.example.jtorrent.identity.IdentityStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IdentityPresenterTest {

    @TempDir
    Path dir;

    @Test
    void showsTheNodeIdOfTheStoredIdentity() throws Exception {
        IdentityPresenter presenter = new IdentityPresenter(new IdentityStore(dir));

        IdentityPresenter.View view = presenter.show();

        assertThat(view).isNotNull();
        assertThat(view.status()).isEqualTo(Status.READY);
        assertThat(view.nodeId()).hasSize(52);
        assertThat(presenter.show().nodeId()).isEqualTo(view.nodeId());
    }

    @Test
    void aDamagedIdentityAsksForConfirmationAndChangesNothingUntilItGetsIt() throws Exception {
        Files.writeString(dir.resolve("identity.json"), "oops");
        IdentityPresenter presenter = new IdentityPresenter(new IdentityStore(dir));

        IdentityPresenter.View view = presenter.show();

        assertThat(view).isNotNull();
        assertThat(view.status()).isEqualTo(Status.NEEDS_CONFIRMATION);
        assertThat(view.nodeId()).isNull();
        assertThat(view.message()).contains("damaged");
        assertThat(Files.readString(dir.resolve("identity.json"))).isEqualTo("oops");

        IdentityPresenter.View after = presenter.confirmReset();
        assertThat(after.status()).isEqualTo(Status.READY);
        assertThat(after.nodeId()).hasSize(52);
    }

    @Test
    void anUnwritableStateDirectoryIsAnErrorWithTheReason() throws Exception {
        Path blocker = Files.writeString(dir.resolve("file"), "x");
        IdentityPresenter presenter = new IdentityPresenter(new IdentityStore(blocker.resolve("state")));

        IdentityPresenter.View view = presenter.show();

        assertThat(view).isNotNull();
        assertThat(view.status()).isEqualTo(Status.ERROR);
        assertThat(view.message()).isNotBlank();
    }
}
