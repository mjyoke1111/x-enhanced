/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.twitter.entity;

import app.morphe.extension.twitter.entity.Debug;
import app.morphe.extension.crimera.PikoUtils;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Lcom/twitter/media/av/model/b0;
public class Video extends Debug {
    private static final Pattern RESOLUTION_PATTERN = Pattern.compile("/(\\d+x\\d+)/");
    private final Object obj;

    public Video(Object obj) {
        super(obj);
        this.obj = obj;
    }

    public static String parseResolution(String mediaUrl) {
        if (mediaUrl == null || mediaUrl.isEmpty()) {
            return null;
        }
        Matcher matcher = RESOLUTION_PATTERN.matcher(mediaUrl);
        return matcher.find() ? matcher.group(1) : null;
    }

    public String getResolution(){
        try {
            return parseResolution(this.getMediaUrl());
        } catch (Exception e) {
            PikoUtils.logger(e);
        }

        return null;
    }

    public Integer getBitrate()
            throws Exception {
        return (Integer) super.getField("a");
    }

    public String getMediaUrl()
            throws Exception {
        return (String) super.getField("b");
    }

    public String getCodec()
            throws Exception {
        return (String) super.getField("c");
    }

    public String getThumbnail()
            throws Exception {
        return (String) super.getField("d");
    }

    public String getExtension()
            throws Exception {
        String codec = this.getCodec();
        if ("video/mp4".equals(codec)) {
            return "mp4";
        }
        if ("video/webm".equals(codec)) {
            return "webm";
        }
        if ("application/x-mpegURL".equals(codec)) {
            return "m3u8";
        }
        return "unknown";
    }



    @Override
    public String toString() {
        try {
            return "Video [getBitrate()=" + this.getBitrate() + ", getMediaUrl()=" + this.getMediaUrl() + ", getCodec()="
                    + this.getCodec()
                    + ", getThumbnail()=" + this.getThumbnail() + ", getExtension()=" + this.getExtension() +", getResolution()=" +this.getResolution()+"]";

        } catch (Exception e) {
            PikoUtils.logger(e);
            return e.getMessage();
        }

    }

}
