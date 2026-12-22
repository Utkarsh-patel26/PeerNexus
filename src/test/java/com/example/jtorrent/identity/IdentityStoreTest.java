package com.example.jtorrent.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class IdentityStoreTest {

    @TempDir
    Path dir;

    @Test
    void firstRunCreatesAnIdentityWhoseSignaturesVerifyAgainstItsNodeId() throws Exception {
        NodeIdentity identity = new IdentityStore(dir).loadOrCreate();

        assertThat(identity).isNotNull();
        assertThat(identity.nodeId()).hasSize(32);
        assertThat(identity.nodeIdText()).hasSize(52).matches("[a-z2-7]+");
        assertThat(Files.isRegularFile(dir.resolve("identity.json"))).isTrue();
        byte[] message = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] signature = identity.sign(message);
        assertThat(NodeIdentity.verify(identity.nodeId(), message, signature)).isTrue();
        assertThat(NodeIdentity.verify(identity.nodeId(), "other".getBytes(StandardCharsets.UTF_8), signature))
                .isFalse();
    }

    @Test
    void theIdentitySurvivesARestart() throws Exception {
        NodeIdentity first = new IdentityStore(dir).loadOrCreate();
        Path restored = Files.createDirectory(dir.resolve("restored"));
        Files.copy(dir.resolve("identity.json"), restored.resolve("identity.json"));
        NodeIdentity second = new IdentityStore(restored).loadOrCreate();

        assertThat(second).isNotNull();
        assertThat(second.nodeId()).isEqualTo(first.nodeId());
        assertThat(second.agreementPublicKey()).isEqualTo(first.agreementPublicKey());
        assertThat(NodeIdentity.verify(first.nodeId(), new byte[] {1}, second.sign(new byte[] {1}))).isTrue();
        assertThat(restored.resolve("identity.json.lock")).doesNotExist();
    }

    @Test
    void concurrentFirstRunsLoadTheSameIdentity() throws Exception {
        int callers = 8;
        var start = new CyclicBarrier(callers);
        try (var workers = Executors.newFixedThreadPool(callers)) {
            List<Future<NodeIdentity>> results = new java.util.ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(workers.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return new IdentityStore(dir).loadOrCreate();
                }));
            }
            List<NodeIdentity> identities = new java.util.ArrayList<>();
            for (Future<NodeIdentity> result : results) {
                identities.add(result.get(10, TimeUnit.SECONDS));
            }
            NodeIdentity saved = new IdentityStore(dir).loadOrCreate();
            for (NodeIdentity identity : identities) {
                assertThat(identity.nodeId()).isEqualTo(saved.nodeId());
                assertThat(identity.agreementPublicKey()).isEqualTo(saved.agreementPublicKey());
            }
        }
        try (var files = Files.list(dir)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList())
                    .containsExactlyInAnyOrder("identity.json", "identity.json.lock");
        }
    }

    @Test
    void twoInstallsGetDifferentIdentities() throws Exception {
        NodeIdentity a = new IdentityStore(Files.createDirectories(dir.resolve("a"))).loadOrCreate();
        NodeIdentity b = new IdentityStore(Files.createDirectories(dir.resolve("b"))).loadOrCreate();

        assertThat(a.nodeId()).isNotEqualTo(b.nodeId());
    }

    @Test
    void theTransportKeyIsItsOwnKeyAndAgreesWithAPeer() throws Exception {
        NodeIdentity a = new IdentityStore(Files.createDirectories(dir.resolve("a"))).loadOrCreate();
        NodeIdentity b = new IdentityStore(Files.createDirectories(dir.resolve("b"))).loadOrCreate();

        assertThat(a.agreementPublicKey()).hasSize(32).isNotEqualTo(a.nodeId());
        assertThat(a.agree(b.agreementPublicKey())).hasSize(32).isEqualTo(b.agree(a.agreementPublicKey()));
    }

    @Test
    void aDamagedFileIsReportedAndLeftAloneNotSilentlyReplaced() throws Exception {
        Path file = dir.resolve("identity.json");
        Files.writeString(file, "{ this is not json");

        assertThatThrownBy(() -> new IdentityStore(dir).loadOrCreate())
                .isInstanceOf(IdentityCorruptedException.class)
                .hasMessageContaining("identity.json")
                .hasMessageContaining("--reset-identity");
        assertThat(Files.readString(file)).isEqualTo("{ this is not json");
    }

    @Test
    @SuppressWarnings("unchecked") // Json.parse gives an Object; this file is known to hold an object
    void aFileWhoseKeysDoNotBelongTogetherIsDamagedToo() throws Exception {
        Path a = Files.createDirectories(dir.resolve("a"));
        Path b = Files.createDirectories(dir.resolve("b"));
        new IdentityStore(a).loadOrCreate();
        new IdentityStore(b).loadOrCreate();
        // the public half of identity b with the private half of identity a
        java.util.Map<String, Object> first = (java.util.Map<String, Object>) com.example.jtorrent.util.Json
                .parse(Files.readString(a.resolve("identity.json")));
        java.util.Map<String, Object> second = (java.util.Map<String, Object>) com.example.jtorrent.util.Json
                .parse(Files.readString(b.resolve("identity.json")));
        first.put("signingPublic", second.get("signingPublic"));
        Files.writeString(dir.resolve("identity.json"), com.example.jtorrent.util.Json.write(first));

        assertThatThrownBy(() -> new IdentityStore(dir).loadOrCreate())
                .isInstanceOf(IdentityCorruptedException.class);
    }

    @Test
    void resetMakesANewIdentityAndKeepsTheOldFile() throws Exception {
        IdentityStore store = new IdentityStore(dir);
        NodeIdentity old = store.loadOrCreate();
        Files.writeString(dir.resolve("identity.json"), "garbage");

        NodeIdentity fresh = store.reset();

        assertThat(fresh).isNotNull();
        assertThat(fresh.nodeId()).isNotEqualTo(old.nodeId());
        assertThat(new IdentityStore(dir).loadOrCreate().nodeId()).isEqualTo(fresh.nodeId());
        assertThat(Files.readString(dir.resolve("identity.json.bak"))).isEqualTo("garbage");
    }

    @Test
    void onAPosixSystemTheKeyFileIsRestrictedToItsOwnerBeforeTheKeysAreWritten() throws Exception {
        PosixFileAttributeView posix = mock(PosixFileAttributeView.class);
        OwnerOnlyFiles permissions = new OwnerOnlyFiles(p -> posix, p -> null);

        new IdentityStore(dir, permissions).loadOrCreate();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<PosixFilePermission>> captor = ArgumentCaptor.forClass(Set.class);
        verify(posix).setPermissions(captor.capture());
        assertThat(captor.getValue()).containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE);
    }

    @Test
    void onWindowsTheAclHasOnlyTheOwner() throws Exception {
        AclFileAttributeView acl = mock(AclFileAttributeView.class);
        UserPrincipal owner = mock(UserPrincipal.class);
        org.mockito.Mockito.when(acl.getOwner()).thenReturn(owner);
        OwnerOnlyFiles permissions = new OwnerOnlyFiles(p -> null, p -> acl);

        new IdentityStore(dir, permissions).loadOrCreate();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AclEntry>> captor = ArgumentCaptor.forClass(List.class);
        verify(acl).setAcl(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).principal()).isSameAs(owner);
        assertThat(captor.getValue().get(0).type()).isEqualTo(AclEntryType.ALLOW);
    }

    @Test
    void aFileSystemThatCanNotBeRestrictedIsAnErrorNotASilentlyOpenKeyFile() {
        OwnerOnlyFiles permissions = new OwnerOnlyFiles(p -> null, p -> null);

        assertThatThrownBy(() -> new IdentityStore(dir, permissions).loadOrCreate())
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("restrict");
        assertThat(dir.resolve("identity.json")).doesNotExist();
    }

    @Test
    void theRealFileSystemAcceptsTheRestriction() throws Exception {
        Path file = Files.createFile(dir.resolve("probe"));
        OwnerOnlyFiles.system().restrict(file);
        assertThat(file).exists();
    }
}
