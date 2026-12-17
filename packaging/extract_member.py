#!/usr/bin/env python3
"""Take one program out of a downloaded .zip or .tar.* archive: extract_member.py <archive> <zip|tar> <name> <out dir>."""
import os
import shutil
import sys
import tarfile
import zipfile

archive, kind, member, out = sys.argv[1:5]


def pick(names):
    """The entry called `member`, at the top or in a bin folder (not the copies of it in examples and docs)."""
    for n in names:
        if n == member or n.endswith("/bin/" + member) or (n.endswith("/" + member) and n.count("/") <= 1):
            return n
    return None


target = os.path.join(out, member)
if kind == "zip":
    with zipfile.ZipFile(archive) as z:
        found = pick([i.filename for i in z.infolist() if not i.is_dir()])
        assert found, f"no {member} in the archive"
        with z.open(found) as src, open(target, "wb") as dst:
            shutil.copyfileobj(src, dst)
else:
    with tarfile.open(archive) as t:
        found = pick([i.name for i in t.getmembers() if i.isfile()])
        assert found, f"no {member} in the archive"
        with t.extractfile(found) as src, open(target, "wb") as dst:
            shutil.copyfileobj(src, dst)
os.chmod(target, 0o755)
print(f"{member}: {os.path.getsize(target)} bytes from {found}")
