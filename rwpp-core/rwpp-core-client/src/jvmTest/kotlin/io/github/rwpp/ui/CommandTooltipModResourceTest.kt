package io.github.rwpp.ui

import androidx.compose.ui.graphics.Color
import com.corrodinggames.rts.game.units.custom.price.CustomPrice
import com.corrodinggames.rts.game.units.custom.resources.CustomResource
import com.corrodinggames.rts.game.units.custom.resources.StoredResources
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CommandTooltipModResourceTest {
    private class StubTexture(w: Int, h: Int) : BitmapOrTexture() {
        init {
            width = w
            height = h
            id = 42
            version = 1
        }
    }

    private fun setField(target: Any, name: String, value: Any?) {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val field = runCatching { cls.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                field.set(target, value)
                return
            }
            cls = cls.superclass
        }
        error("Field $name not found on ${target.javaClass.name}")
    }

    private fun newCustomResource(
        key: String,
        icon: BitmapOrTexture?,
        iconInText: Boolean,
        hideNameInText: Boolean,
        color: Int? = null,
        colorInText: Boolean = true,
    ): CustomResource {
        val resource = CustomResource.getOrCreate(key, false, true)
        resource.iconImage = icon
        resource.iconImageUseInText = iconInText
        resource.displayColorUseInText = colorInText
        setField(resource, "hideNameWhenIconShownInText", hideNameInText)
        setField(resource, "displayColor", color)
        return resource
    }

    @Test
    fun `tooltipCostText emits inline icon hides name when configured and applies resource color`() {
        val icon = StubTexture(32, 16)
        val resource = newCustomResource(
            key = "rwpp_test_icon_oil",
            icon = icon,
            iconInText = true,
            hideNameInText = true,
            color = 0xFF33AAFF.toInt(),
            colorInText = true,
        )
        val price = CustomPrice().apply {
            customResources = StoredResources().apply { addAmount(resource, 25.0) }
        }
        val inlineIcons = LinkedHashMap<String, CommandTooltipInlineIcon>()
        val formatted = assertNotNull(price.tooltipCostText(emptySet(), inlineIcons))

        assertEquals(1, inlineIcons.size)
        val (iconId, iconSpec) = inlineIcons.entries.single()
        assertEquals(icon, iconSpec.texture)
        assertEquals(2f, iconSpec.aspectRatio)

        val inlineAnnotations = formatted.getStringAnnotations("androidx.compose.foundation.text.inlineContent", 0, formatted.length)
        assertEquals(1, inlineAnnotations.size)
        assertEquals(iconId, inlineAnnotations.single().item)

        // hideNameWhenIconShownInText=true suppresses the raw key name when the inline icon is emitted.
        assertTrue(!formatted.text.contains("rwpp_test_icon_oil"), "Expected label hidden beside icon: '${formatted.text}'")
        assertTrue(formatted.text.contains("25"))

        // Resource displayColor is applied when affordable.
        assertTrue(formatted.spanStyles.any { it.item.color == Color(0xFF33AAFF) })

        // Shortage color overrides displayColor when the player cannot afford the resource.
        val shortageIcons = LinkedHashMap<String, CommandTooltipInlineIcon>()
        val shortageText = assertNotNull(price.tooltipCostText(setOf(resource), shortageIcons))
        assertTrue(shortageText.spanStyles.any { it.item.color == Color(0xFFFF6262) })
        assertTrue(shortageText.spanStyles.none { it.item.color == Color(0xFF33AAFF) })
    }

    @Test
    fun `tooltipCostText omits icon and keeps label when iconImageUseInText is false`() {
        val icon = StubTexture(16, 16)
        val resource = newCustomResource(
            key = "rwpp_test_no_text_icon",
            icon = icon,
            iconInText = false,
            hideNameInText = true,
        )
        val price = CustomPrice().apply {
            customResources = StoredResources().apply { addAmount(resource, 10.0) }
        }
        val inlineIcons = LinkedHashMap<String, CommandTooltipInlineIcon>()
        val formatted = assertNotNull(price.tooltipCostText(emptySet(), inlineIcons))

        assertTrue(inlineIcons.isEmpty())
        assertTrue(formatted.text.contains("rwpp_test_no_text_icon"))
        assertTrue(formatted.text.contains("10"))
    }

    @Test
    fun `tooltipIconAspectRatio clamps extreme icon aspect ratios`() {
        assertEquals(0.5f, tooltipIconAspectRatio(StubTexture(4, 32)))
        assertEquals(3f, tooltipIconAspectRatio(StubTexture(96, 16)))
        assertEquals(1f, tooltipIconAspectRatio(StubTexture(24, 24)))
    }
}
