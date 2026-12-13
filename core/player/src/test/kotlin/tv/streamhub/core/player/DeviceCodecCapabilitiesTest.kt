package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.VideoCodecPreference

class DeviceCodecCapabilitiesTest {

    @Test
    fun `detects hardware AV1 and HEVC decoders while ignoring software codecs and encoders`() {
        val modernTvBox = DeviceCodecCapabilities.fromSnapshots(
            listOf(
                CodecDescriptorSnapshot(
                    name = "c2.amlogic.av1.decoder",
                    isEncoder = false,
                    supportedTypes = listOf("video/av01"),
                    isHardwareAcceleratedApi29 = true,
                    isSoftwareOnlyApi29 = false,
                ),
                CodecDescriptorSnapshot(
                    name = "OMX.amlogic.hevc.decoder.awesome",
                    isEncoder = false,
                    supportedTypes = listOf("video/hevc"),
                    isHardwareAcceleratedApi29 = true,
                    isSoftwareOnlyApi29 = false,
                ),
            ),
        )
        assertTrue(modernTvBox.supportsHardwareAv1)
        assertTrue(modernTvBox.supportsHardwareHevc)
        assertEquals("av1,h265,h264", modernTvBox.resolveTwitchSupportedCodecs(VideoCodecPreference.AUTO))

        val softwareOnlyBox = DeviceCodecCapabilities.fromSnapshots(
            listOf(
                CodecDescriptorSnapshot(
                    name = "c2.android.av1.decoder",
                    isEncoder = false,
                    supportedTypes = listOf("video/av01"),
                    isHardwareAcceleratedApi29 = false,
                    isSoftwareOnlyApi29 = true,
                ),
                CodecDescriptorSnapshot(
                    name = "OMX.google.hevc.decoder",
                    isEncoder = false,
                    supportedTypes = listOf("video/hevc"),
                ),
                CodecDescriptorSnapshot(
                    name = "OMX.rk.video_encoder.hevc",
                    isEncoder = true,
                    supportedTypes = listOf("video/hevc"),
                ),
            ),
        )
        assertFalse(softwareOnlyBox.supportsHardwareAv1)
        assertFalse(softwareOnlyBox.supportsHardwareHevc)
        assertEquals("h264", softwareOnlyBox.resolveTwitchSupportedCodecs(VideoCodecPreference.AUTO))
    }

    @Test
    fun `resolves Twitch supported_codecs for HEVC-only boxes and manual user overrides`() {
        val hevcOnlyTv = DeviceCodecCapabilities(
            supportsHardwareAv1 = false,
            supportsHardwareHevc = true,
        )
        assertEquals("h265,h264", hevcOnlyTv.resolveTwitchSupportedCodecs(VideoCodecPreference.AUTO))
        assertEquals("av1,h265,h264", hevcOnlyTv.resolveTwitchSupportedCodecs(VideoCodecPreference.PREFER_HEVC_AV1))
        assertEquals("h264", hevcOnlyTv.resolveTwitchSupportedCodecs(VideoCodecPreference.H264_ONLY))

        val legacyApi23Box = DeviceCodecCapabilities(
            supportsHardwareAv1 = false,
            supportsHardwareHevc = false,
        )
        assertEquals("av1,h265,h264", legacyApi23Box.resolveTwitchSupportedCodecs(VideoCodecPreference.PREFER_HEVC_AV1))
        assertEquals("h264", legacyApi23Box.resolveTwitchSupportedCodecs(VideoCodecPreference.H264_ONLY))
    }
}
