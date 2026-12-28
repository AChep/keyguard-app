package com.artemchep.keyguard.feature.home.navigation

import com.artemchep.keyguard.common.model.DCipherFilter
import com.artemchep.keyguard.common.model.NavItemRef
import com.artemchep.keyguard.common.model.NavItemSpec
import com.artemchep.keyguard.common.model.NavItemsConfig
import com.artemchep.keyguard.common.model.NavItemsConfigDefaults
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.RouteDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Instant

class HomeNavigationItemTest {
    @Test
    fun `built-in home routes have stable descriptors`() {
        assertEquals(RouteDescriptor.SendList(), homeSendsRoute.descriptor)
        assertEquals(
            RouteDescriptor.Generator(
                username = true,
                password = true,
                sshKey = true,
                gpgKey = true,
            ),
            homeGeneratorRoute.descriptor,
        )
        assertEquals(RouteDescriptor.GpgTools, homeGpgToolsRoute.descriptor)
        assertEquals(RouteDescriptor.Watchtower(), homeWatchtowerRoute.descriptor)
        assertEquals(RouteDescriptor.Settings, homeSettingsRoute.descriptor)

        val items = resolveHomeNavigationItems(
            config = NavItemsConfigDefaults.defaultConfig(),
            cipherFilters = emptyList(),
        )
        items.forEach { item ->
            assertFalse(
                item.route.descriptor is RouteDescriptor.Unmapped,
                "${item.key} must have a stable route descriptor",
            )
        }
    }

    @Test
    fun `resolver maps built-ins in configured order`() {
        val config = NavItemsConfigDefaults.defaultConfig()

        val items = resolveHomeNavigationItems(
            config = config,
            cipherFilters = emptyList(),
        )

        assertEquals(
            NavItemsConfigDefaults.builtInKeys,
            items.map { (it.spec.ref as NavItemRef.BuiltIn).key },
        )
        assertEquals(homeVaultRoute, items.first().route)

        val gpgTools = items.single {
            it.spec.ref == NavItemRef.BuiltIn(NavItemsConfigDefaults.BUILT_IN_GPG_TOOLS)
        }
        assertEquals(homeGpgToolsRoute, gpgTools.route)
        assertEquals("gpg_tools", gpgTools.stackId)
        assertEquals(HOME_NAV_GPG_TOOLS_TEST_TAG, gpgTools.testTag)
    }

    @Test
    fun `resolver excludes user-hidden items`() {
        val config = NavItemsConfig(
            items = listOf(
                NavItemSpec(
                    ref = NavItemRef.BuiltIn(NavItemsConfigDefaults.BUILT_IN_SENDS),
                    visible = false,
                ),
                NavItemSpec(
                    ref = NavItemRef.BuiltIn(NavItemsConfigDefaults.BUILT_IN_SETTINGS),
                    visible = true,
                ),
            ),
        )

        val items = resolveHomeNavigationItems(
            config = config,
            cipherFilters = emptyList(),
        )

        assertEquals(1, items.size)
        assertEquals(
            NavItemRef.BuiltIn(NavItemsConfigDefaults.BUILT_IN_SETTINGS),
            items.single().spec.ref,
        )
    }

    @Test
    fun `resolver creates filtered vault routes for custom filters`() {
        val filter = cipherFilter(
            id = 42L,
            name = "Work",
        )
        val config = NavItemsConfig(
            items = listOf(
                NavItemSpec(
                    ref = NavItemRef.CipherFilter(filter.id),
                ),
            ),
        )

        val item = resolveHomeNavigationItems(
            config = config,
            cipherFilters = listOf(filter),
        ).single()

        val route = assertIs<VaultRoute>(item.route)
        assertEquals("Work", route.args.appBar?.title)
        assertEquals(false, route.args.preselect)
        assertEquals(false, route.args.canAddSecrets)
        assertEquals("cipher_filter:42", item.stackId)
        assertEquals(TextHolder.Value("Work"), item.label)
    }

    @Test
    fun `resolver omits missing custom filters but keeps other items`() {
        val config = NavItemsConfig(
            items = listOf(
                NavItemSpec(
                    ref = NavItemRef.CipherFilter("missing"),
                ),
                NavItemSpec(
                    ref = NavItemRef.BuiltIn(NavItemsConfigDefaults.BUILT_IN_VAULT),
                ),
            ),
        )

        val items = resolveHomeNavigationItems(
            config = config,
            cipherFilters = emptyList(),
        )

        assertEquals(1, items.size)
        assertEquals(
            NavItemRef.BuiltIn(NavItemsConfigDefaults.BUILT_IN_VAULT),
            items.single().spec.ref,
        )
    }

    private fun cipherFilter(
        id: Long,
        name: String,
    ) = DCipherFilter(
        idRaw = id,
        icon = null,
        name = name,
        filter = emptyMap(),
        updatedDate = Instant.fromEpochMilliseconds(0),
        createdDate = Instant.fromEpochMilliseconds(0),
    )
}
