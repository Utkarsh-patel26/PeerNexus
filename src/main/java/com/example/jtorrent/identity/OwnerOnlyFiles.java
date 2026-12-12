package com.example.jtorrent.identity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Makes a file readable and writable by its owner only, through the attribute views the file system offers. */
public final class OwnerOnlyFiles {

  private final Function<Path, PosixFileAttributeView> posix;
  private final Function<Path, AclFileAttributeView> acl;

  /**
   * The views of the real file system.
   *
   * @return an instance using POSIX permissions where there are any, otherwise the ACL
   */
  public static OwnerOnlyFiles system() {
    return new OwnerOnlyFiles(p -> Files.getFileAttributeView(p, PosixFileAttributeView.class),
        p -> Files.getFileAttributeView(p, AclFileAttributeView.class));
  }

  /**
   * Views supplied by the caller (a test can hand in fakes).
   *
   * @param posix gives the POSIX view of a file, or null when the file system has none
   * @param acl gives the ACL view of a file, or null when the file system has none
   */
  public OwnerOnlyFiles(Function<Path, PosixFileAttributeView> posix, Function<Path, AclFileAttributeView> acl) {
    this.posix = posix;
    this.acl = acl;
  }

  /**
   * Restrict a file to its owner.
   *
   * @param file an existing file
   * @throws IOException if the file system offers no way to restrict it, or refuses
   */
  public void restrict(Path file) throws IOException {
    PosixFileAttributeView posixView = posix.apply(file);
    if (posixView != null) {
      posixView.setPermissions(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
      return;
    }
    AclFileAttributeView aclView = acl.apply(file);
    if (aclView != null) {
      UserPrincipal owner = aclView.getOwner();
      AclEntry entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
          .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
      aclView.setAcl(List.of(entry));
      return;
    }
    throw new IOException("Cannot restrict " + file + " to its owner: the file system has neither POSIX "
        + "permissions nor ACLs. Put the state directory on a file system that has one.");
  }
}
