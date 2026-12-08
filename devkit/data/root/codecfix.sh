# Smooth Disney+ (and other "first decoder by type" players) on the IHU629G head unit.
#
# Problem (systrace 2026-12-07): OMX.MTK.VIDEO.DECODER.AVC hands decoded frames out in batches of 4 every ~167 ms
# for 640x360/848x480 H.264 (it rejects every nBufferCountActual other than its own), so ExoPlayer renders 2 and
# drops 2 -> 7-10 fps. OMX.google.h264.decoder plays the same streams at 24 fps (~38% of one core).
# Fix: the codec list lists OMX.google.h264.decoder BEFORE the MTK AVC decoder. Everything else (VP9, HEVC, encoders)
# keeps its original order, so YouTube stays on OMX.MTK.VIDEO.DECODER.VP9 and ExoPlayer apps that sort software
# decoders last still get the hardware AVC decoder.
#
# Files (copies of the vendor XML, edited; kept on the car only, not in this repo):
#   /data/local/tmp/ex2codec/media_codecs.xml                 = /vendor/etc/media_codecs.xml + an inline <Decoders>
#                                                               block with OMX.google.h264.decoder before the MTK include
#   /data/local/tmp/ex2codec/media_codecs_google_video_le.xml = original minus the OMX.google.h264.decoder block
# Bind mounts are lost on reboot; RootFix runs this again (OAKHEN pauses the dashcam around the media restart).
# Undo: umount /vendor/etc/media_codecs.xml /vendor/etc/media_codecs_google_video_le.xml;
#       setprop ctl.restart mediacodec; setprop ctl.restart media
D=/data/local/tmp/ex2codec
M=/vendor/etc/media_codecs.xml
G=/vendor/etc/media_codecs_google_video_le.xml
if [ ! -f $D/media_codecs.xml ] || [ ! -f $D/media_codecs_google_video_le.xml ]; then echo CODEC_MISSING; exit 0; fi
if grep -q " $M " /proc/self/mountinfo; then echo CODEC_OK; exit 0; fi
grep -q "OMX.google.h264.decoder" $D/media_codecs.xml || { echo CODEC_BADFILE; exit 0; }
chmod 644 $D/*.xml
chcon u:object_r:vendor_configs_file:s0 $D/media_codecs.xml $D/media_codecs_google_video_le.xml
mount -o bind $D/media_codecs.xml $M || { echo CODEC_FAIL; exit 0; }
mount -o bind $D/media_codecs_google_video_le.xml $G || { umount $M; echo CODEC_FAIL; exit 0; }
setprop ctl.restart mediacodec
sleep 2
setprop ctl.restart media
sleep 3
echo CODEC_FIXED
