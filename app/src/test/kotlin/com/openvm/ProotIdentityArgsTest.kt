package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ProotRunner.prootIdentityArgs: the session-identity → proot identity flag
 * mapping used right after --link2symlink in the classic proot command line.
 *
 * Contract: sudo / root / unknown modes always fake root ("-0"); the
 * restricted-user mode uses "-i uid:gid" only with a real (non 0:0) uid:gid.
 */
class ProotIdentityArgsTest {

    @Test
    fun sudoRootAndUnknownModesAlwaysUseFakeRoot() {
        for (mode in listOf(
            ContainerConfig.USER_TYPE_SUDO,
            ContainerConfig.USER_TYPE_ROOT,
            "admin",
            ""
        )) {
            assertEquals("identity args for $mode (no uid)", listOf("-0"), ProotRunner.prootIdentityArgs(mode, null))
            // A resolvable uid must never downgrade a sudo/root/unknown session.
            assertEquals("identity args for $mode (with uid)", listOf("-0"), ProotRunner.prootIdentityArgs(mode, 1000 to 1000))
        }
        // Null userType (legacy callers / unresolved mode) behaves like sudo.
        assertEquals(listOf("-0"), ProotRunner.prootIdentityArgs(null, null))
        assertEquals(listOf("-0"), ProotRunner.prootIdentityArgs(null, 1000 to 1000))
    }

    @Test
    fun userModeWithRealUidUsesDashIUidGid() {
        assertEquals(
            listOf("-i", "1000:1000"),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, 1000 to 1000)
        )
        assertEquals(
            listOf("-i", "1001:1001"),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, 1001 to 1001)
        )
        // uid and gid may legitimately differ (e.g. a dedicated group)
        assertEquals(
            listOf("-i", "1000:100"),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, 1000 to 100)
        )
    }

    @Test
    fun userModeFallsBackToFakeRootWithoutUidOrWithZeroZero() {
        // uid could not be resolved from the guest passwd
        assertEquals(
            listOf("-0"),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, null)
        )
        // uid resolved to root (0:0) — restricted-user mode is pointless there
        assertEquals(
            listOf("-0"),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, 0 to 0)
        )
    }

    @Test
    fun guestIdentityEnvConstantNamesAreStable() {
        // The guest sudo re-exec wrapper and prootCommand must agree on these names.
        assertEquals("OPENVM_PROOT_ROOTFS", ProotRunner.ENV_PROOT_ROOTFS)
        assertEquals("OPENVM_PROOT_BIN", ProotRunner.ENV_PROOT_BIN)
        assertEquals("OPENVM_HOST_TMP", ProotRunner.ENV_HOST_TMP)
    }

    @Test
    fun identityArgsAlwaysFitTheProotIdentitySlot() {
        // Whatever the mode, the result is exactly the 1-or-2-token identity
        // block appended after --link2symlink (never flags like -r/-b).
        for (args in listOf(
            ProotRunner.prootIdentityArgs(null, null),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_SUDO, 1000 to 1000),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_ROOT, 1000 to 1000),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, 1000 to 1000),
            ProotRunner.prootIdentityArgs(ContainerConfig.USER_TYPE_USER, null)
        )) {
            assertTrue(args.size == 1 || args.size == 2)
            assertTrue(args.first() == "-0" || args.first() == "-i")
            if (args.first() == "-0") {
                assertEquals(1, args.size)
            } else {
                assertEquals(2, args.size)
                assertTrue(args[1].contains(":"))
            }
        }
    }
}
