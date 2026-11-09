/*
 * Samsung adds extra MIME types to libstagefright_foundation; the stock
 * libstagefright_omx_vendor.so references them. Values taken from the stock
 * J330FNXXS4CUD5 libstagefright_foundation.so (scripts/22-stock-mimes.sh).
 */
namespace android {

extern const char *MEDIA_MIMETYPE_AUDIO_APE;
extern const char *MEDIA_MIMETYPE_AUDIO_IMA;
extern const char *MEDIA_MIMETYPE_AUDIO_WMA;
extern const char *MEDIA_MIMETYPE_AUDIO_EVRC;
extern const char *MEDIA_MIMETYPE_VIDEO_MP43;
extern const char *MEDIA_MIMETYPE_VIDEO_WMV1;
extern const char *MEDIA_MIMETYPE_VIDEO_WMV2;
extern const char *MEDIA_MIMETYPE_VIDEO_WMV3;
extern const char *MEDIA_MIMETYPE_VIDEO_WVC1;

const char *MEDIA_MIMETYPE_AUDIO_APE = "audio/x-ape";
const char *MEDIA_MIMETYPE_AUDIO_IMA = "audio/x-ima";
const char *MEDIA_MIMETYPE_AUDIO_WMA = "audio/x-ms-wma";
const char *MEDIA_MIMETYPE_AUDIO_EVRC = "audio/evrc";
const char *MEDIA_MIMETYPE_VIDEO_MP43 = "video/mp43";
const char *MEDIA_MIMETYPE_VIDEO_WMV1 = "video/x-ms-wmv7";
const char *MEDIA_MIMETYPE_VIDEO_WMV2 = "video/x-ms-wmv8";
const char *MEDIA_MIMETYPE_VIDEO_WMV3 = "video/x-ms-wmv";
const char *MEDIA_MIMETYPE_VIDEO_WVC1 = "video/wvc1";

}  // namespace android
