#!/usr/bin/env python3
"""t10_pq_standards — the post-quantum layer stays NIST-standard and wired.

The PQ upgrade (FIPS 203 ML-KEM-768, FIPS 204 ML-DSA-65, FIPS 205
SLH-DSA-128s through Bouncy Castle) is a security contract, not just a
feature. Whatever refactors land later, these invariants must hold:

  1. app/build.gradle.kts pins org.bouncycastle:bcprov-jdk18on to an exact
     dotted version — no '+', SNAPSHOT, Maven range or other floating spec
     (the PQ classes and their tests are verified against that exact jar);
  2. PQCrypto.kt instantiates the NIST parameter sets
     (MLKEMParameters.ml_kem_768, MLDSAParameters.ml_dsa_65,
     SLHDSAParameters.sha2_128s) and documents the FIPS 203/204/205
     standards it implements;
  3. BackupCrypto.kt keeps the v3 backup format: MAGIC_V3 = "PLBK3" plus
     the ML-DSA-65 footer magic, and refuses a footer that fails
     verification (PQTamperedBackupException);
  4. the PQ unit tests exist — PQCryptoTest.kt, PQKeyringTest.kt and
     BackupCryptoPqFooterTest.kt under app/src/test, each with at least
     five @Test methods;
  5. GuestPasswordVault.kt keeps its legacy-plaintext fallback (a code
     path mentioning 'legacy'), so preference values written by pre-PQ
     app versions still load;
  6. no hardcoded key material ships in the pq package: no .kt file under
     app/src/main/kotlin/com/openvm/pq/ may carry a standalone hex
     literal of 64+ characters — key material is generated at runtime.
"""

import os
import re
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

GRADLE = "app/build.gradle.kts"
PQ_PACKAGE = "app/src/main/kotlin/com/openvm/pq"
PQCRYPTO = PQ_PACKAGE + "/PQCrypto.kt"
BACKUP_CRYPTO = "app/src/main/kotlin/com/openvm/BackupCrypto.kt"
VAULT = PQ_PACKAGE + "/GuestPasswordVault.kt"
UNIT_ROOT = "app/src/test"

# 'org.bouncycastle:bcprov-jdk18on:1.80' — capture the version spec.
BC_DECLARATION = re.compile(r"org\.bouncycastle:bcprov-jdk18on:([^\"'\s]+)")
# An exact pin is a plain dotted number (1.80); anything else — '1.+',
# '1.80-SNAPSHOT', '[1.80,2)', 'latest' — is floating and rejected.
EXACT_PIN = re.compile(r"[0-9]+(?:\.[0-9]+)*")

# (description, file, exact substring that must appear)
REQUIRED_SUBSTRINGS = [
    ("PQCrypto.kt instantiates the FIPS 203 ML-KEM-768 parameter set",
     PQCRYPTO, "MLKEMParameters.ml_kem_768"),
    ("PQCrypto.kt instantiates the FIPS 204 ML-DSA-65 parameter set",
     PQCRYPTO, "MLDSAParameters.ml_dsa_65"),
    ("PQCrypto.kt instantiates the FIPS 205 SLH-DSA-128s parameter set",
     PQCRYPTO, "SLHDSAParameters.sha2_128s"),
    ("PQCrypto.kt documents FIPS 203",
     PQCRYPTO, "FIPS 203"),
    ("PQCrypto.kt documents FIPS 204",
     PQCRYPTO, "FIPS 204"),
    ("PQCrypto.kt documents FIPS 205",
     PQCRYPTO, "FIPS 205"),
    ("BackupCrypto.kt defines the v3 backup format magic",
     BACKUP_CRYPTO, 'MAGIC_V3 = "PLBK3"'),
    ("BackupCrypto.kt defines the ML-DSA-65 footer magic",
     BACKUP_CRYPTO, 'FOOTER_MAGIC = "PQD1-MLDSA65"'),
    ("BackupCrypto.kt refuses tampered post-quantum footers",
     BACKUP_CRYPTO, "PQTamperedBackupException"),
]

# The PQ unit-test suite: (class file, minimum @Test methods).
REQUIRED_TESTS = [
    ("PQCryptoTest.kt", 5),
    ("PQKeyringTest.kt", 5),
    ("BackupCryptoPqFooterTest.kt", 5),
]
TEST_ANNOTATION = re.compile(r"@Test\b")

# A standalone 64+-character hex run — the shape of an embedded key/seed.
HEX_KEY_MATERIAL = re.compile(r"\b[0-9a-fA-F]{64,}\b")

# The legacy-plaintext fallback: the vault must still mention it.
LEGACY_FALLBACK = re.compile(r"legacy", re.IGNORECASE)


def _read(rel_path, failures):
    """Read a repo text file; a missing file records a failure, returns None."""
    try:
        return _common.read_text(rel_path)
    except OSError:
        failures.append(f"{rel_path} is missing")
        print(f"  violation: {rel_path} is missing")
        return None


def main():
    failures = []

    # 1. Bouncy Castle pinned to an exact version.
    gradle = _read(GRADLE, failures)
    if gradle is not None:
        pins = BC_DECLARATION.findall(gradle)
        if not pins:
            failures.append("org.bouncycastle:bcprov-jdk18on is not declared "
                            f"in {GRADLE}")
            print(f"  violation: org.bouncycastle:bcprov-jdk18on dependency is "
                  f"missing from {GRADLE}")
        else:
            floating = [v for v in pins if not EXACT_PIN.fullmatch(v)]
            if floating:
                failures.append(f"bcprov-jdk18on not exactly pinned: {floating}")
                print(f"  violation: bcprov-jdk18on version spec is floating: {floating}")
            else:
                print(f"  ok: bcprov-jdk18on declared at exact version(s) "
                      f"{sorted(set(pins))}")

    # 2 + 3. NIST parameter sets, FIPS docs, v3 backup format.
    texts = {path: _read(path, failures) for path in (PQCRYPTO, BACKUP_CRYPTO)}
    for desc, path, needle in REQUIRED_SUBSTRINGS:
        if texts[path] is None:
            continue  # already failed above as a missing file
        if needle in texts[path]:
            print(f"  ok: {desc}")
        else:
            failures.append(f"{desc}  [{path}]")
            print(f"  MISSING: {desc}  [{path}, expected substring: {needle!r}]")

    # 4. the PQ unit tests exist with real coverage.
    unit_kts = {os.path.basename(rel): rel
                for rel in _common.iter_files(UNIT_ROOT, suffixes=(".kt",))}
    for name, minimum in REQUIRED_TESTS:
        rel = unit_kts.get(name)
        if rel is None:
            failures.append(f"{name} not found under {UNIT_ROOT}")
            print(f"  violation: {name} not found under {UNIT_ROOT}")
            continue
        count = len(TEST_ANNOTATION.findall(_common.read_text(rel)))
        if count < minimum:
            failures.append(f"{rel} has only {count} @Test method(s), "
                            f"need >= {minimum}")
            print(f"  violation: {rel} has {count} @Test method(s), "
                  f"need >= {minimum}")
        else:
            print(f"  ok: {rel} has {count} @Test method(s) (>= {minimum})")

    # 5. legacy-plaintext fallback in the guest password vault.
    vault = _read(VAULT, failures)
    if vault is not None:
        if LEGACY_FALLBACK.search(vault):
            print("  ok: GuestPasswordVault.kt keeps the legacy-plaintext fallback")
        else:
            failures.append("GuestPasswordVault.kt lost the legacy-plaintext "
                            "fallback")
            print("  violation: GuestPasswordVault.kt no longer mentions a "
                  "legacy fallback")

    # 6. no hardcoded key material in the pq package.
    pq_files = list(_common.iter_files(PQ_PACKAGE, suffixes=(".kt",)))
    if not pq_files:
        failures.append(f"no .kt files under {PQ_PACKAGE}")
        print(f"  violation: the pq package {PQ_PACKAGE} is empty or missing")
    else:
        for rel in pq_files:
            for match in HEX_KEY_MATERIAL.finditer(_common.read_text(rel)):
                fragment = match.group(0)[:16] + "..."
                failures.append(f"hardcoded hex key material in {rel} ({fragment})")
                print(f"  violation: hardcoded hex key material in {rel} "
                      f"({fragment})")
        if not any("hardcoded hex key material" in f for f in failures):
            print(f"  ok: {len(pq_files)} .kt file(s) in the pq package carry no "
                  f"hardcoded hex key material")

    if failures:
        print(f"t10_pq_standards: FAIL — {len(failures)} violation(s)")
        return 1
    print("t10_pq_standards: PASS — exact bcprov pin, NIST parameter sets + "
          "FIPS docs, PLBK3 ML-DSA-65 footer, PQ unit tests, legacy vault "
          "fallback, no hardcoded key material")
    return 0


if __name__ == "__main__":
    sys.exit(main())
