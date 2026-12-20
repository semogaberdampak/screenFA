package org.client.scrcpy.model;

import java.nio.ByteBuffer;

/**
 * Created by Alexandr Golovach on 27.06.16.
 * https://www.github.com/alexmprog/VideoCodec
 */

public class VideoPacket extends MediaPacket<VideoPacket> {

    public Flag flag;
    public long presentationTimeStamp;
    public byte[] data;

    public VideoPacket() {
    }

    public VideoPacket(Type type, Flag flag, long presentationTimeStamp, byte[] data) {
        this.type = type;
        this.flag = flag;
        this.presentationTimeStamp = presentationTimeStamp;
        this.data = data;
    }

    // create packet from byte array
    public VideoPacket fromArray(byte[] values) {
        VideoPacket videoPacket = new VideoPacket();

        // should be a type value - 1 byte
        byte typeValue = values[0];
        // should be a flag value - 1 byte
        byte flagValue = values[1];

        videoPacket.type = Type.getType(typeValue);
        videoPacket.flag = Flag.getFlag(flagValue);

        // should be 8 bytes for timestamp
        byte[] timeStamp = new byte[8];
        System.arraycopy(values, 2, timeStamp, 0, 8);
        videoPacket.presentationTimeStamp = ByteUtils.bytesToLong(timeStamp);

        // all other bytes is data
        int dataLength = values.length - 10;
        byte[] data = new byte[dataLength];
        System.arraycopy(values, 10, data, 0, dataLength);
        videoPacket.data = data;

        return videoPacket;
    }

    public static VideoPacket readHead(byte[] values) {
        VideoPacket videoPacket = new VideoPacket();

        // should be a type value - 1 byte
        byte typeValue = values[0];
        // should be a flag value - 1 byte
        byte flagValue = values[1];

        videoPacket.type = Type.getType(typeValue);
        videoPacket.flag = VideoPacket.Flag.getFlag(flagValue);

        // should be 8 bytes for timestamp
        byte[] timeStamp = new byte[8];
        System.arraycopy(values, 2, timeStamp, 0, 8);
        videoPacket.presentationTimeStamp = ByteUtils.bytesToLong(timeStamp);

        videoPacket.data = null;

        return videoPacket;
    }

    public int headLength(){
        return 10;
    }

    // create byte array
    public static byte[] toArray(Type type, Flag flag, long presentationTimeStamp, byte[] data) {

        // should be 4 bytes for packet size
        byte[] bytes = ByteUtils.intToBytes(10 + data.length);

        int packetSize = 14 + data.length; // 4 - inner packet size 1 - type + 1 - flag + 8 - timeStamp + data.length
        byte[] values = new byte[packetSize];

        System.arraycopy(bytes, 0, values, 0, 4);

        // set type value
        values[4] = type.getType();
        // set flag value
        values[5] = flag.getFlag();
        // set timeStamp
        byte[] longToBytes = ByteUtils.longToBytes(presentationTimeStamp);
        System.arraycopy(longToBytes, 0, values, 6, longToBytes.length);

        // set data array
        System.arraycopy(data, 0, values, 14, data.length);
        return values;
    }

    // should call on inner packet
    public static boolean isVideoPacket(byte[] values) {
        return values[0] == Type.VIDEO.getType();
    }

    public static StreamSettings getStreamSettings(byte[] buffer) {
        return getStreamSettings(buffer, false);
    }

    public static StreamSettings getStreamSettings(byte[] buffer, boolean hevc) {
        StreamSettings streamSettings = new StreamSettings();
        if (buffer == null || buffer.length == 0) {
            return streamSettings;
        }
        if (hevc) {
            // HEVC MediaCodec expects VPS/SPS/PPS together in csd-0
            streamSettings.sps = ByteBuffer.wrap(buffer);
            streamSettings.pps = null;
            return streamSettings;
        }

        // First NAL starts at the first Annex-B start code.
        int firstStart = findStartCode(buffer, 0);
        if (firstStart < 0) {
            // Not Annex-B: pass the buffer as-is.
            streamSettings.sps = ByteBuffer.wrap(buffer);
            return streamSettings;
        }
        int firstNal = firstStart + startCodeLength(buffer, firstStart);
        // Find the start code of the PPS (second NAL).
        int secondStart = findStartCode(buffer, firstNal);
        if (secondStart < 0) {
            // Only one NAL present (some encoders send SPS and PPS separately).
            streamSettings.sps = ByteBuffer.wrap(buffer);
            return streamSettings;
        }

        byte[] sps = new byte[secondStart];
        System.arraycopy(buffer, 0, sps, 0, sps.length);
        byte[] pps = new byte[Math.max(0, buffer.length - secondStart)];
        if (pps.length > 0) {
            System.arraycopy(buffer, secondStart, pps, 0, pps.length);
        }

        streamSettings.sps = ByteBuffer.wrap(sps, 0, sps.length);
        streamSettings.pps = pps.length > 0 ? ByteBuffer.wrap(pps, 0, pps.length) : null;
        return streamSettings;
    }

    private static int startCodeLength(byte[] buffer, int startCodePos) {
        return (startCodePos + 3 < buffer.length && buffer[startCodePos + 3] == 0x01) ? 4 : 3;
    }

    private static int findStartCode(byte[] buffer, int from) {
        for (int i = Math.max(0, from); i + 2 < buffer.length; i++) {
            if (buffer[i] == 0x00 && buffer[i + 1] == 0x00) {
                if (buffer[i + 2] == 0x01) {
                    return i;
                }
                if (i + 3 < buffer.length && buffer[i + 2] == 0x00 && buffer[i + 3] == 0x01) {
                    return i;
                }
            }
        }
        return -1;
    }

    public byte[] toByteArray() {
        return toArray(type, flag, presentationTimeStamp, data);
    }

    public enum Flag {

        FRAME((byte) 0), KEY_FRAME((byte) 1), CONFIG((byte) 2), END((byte) 4);

        private byte type;

        Flag(byte type) {
            this.type = type;
        }

        public static Flag getFlag(byte value) {
            for (Flag type : Flag.values()) {
                if (type.getFlag() == value) {
                    return type;
                }
            }

            return null;
        }

        public byte getFlag() {
            return type;
        }
    }

    public static class StreamSettings {
        public ByteBuffer pps;
        public ByteBuffer sps;
    }
}
