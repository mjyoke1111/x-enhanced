/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */


package app.morphe.extension.instagram.entity;

import app.morphe.extension.crimera.PikoUtils;

public class DeveloperOptionsItem {

    private long mobileConfigSpecifier;
    private String universalName;
    private String paramName;
    private String universalId;
    private String paramId;

    // This class is instantiated for every single MobileConfig flag check hooked by HookFlags
    // (every feature-flag/A-B-test read anywhere in the app), so both the helper Class<?> and
    // its reflective A00(long) Method handle are cached to avoid per-check reflection churn.
    private static volatile Class<?> universalIdHelperClassCache;
    private static volatile java.lang.reflect.Method universalIdHelperMethodCache;

    public DeveloperOptionsItem(long mobileConfigSpecifier, String universalName, String paramName) {
        this.mobileConfigSpecifier = mobileConfigSpecifier;
        this.universalName = universalName;
        this.paramName = paramName;

        this.universalId = this.getUniversalId(mobileConfigSpecifier);
        this.paramId = this.getParamId(mobileConfigSpecifier);
    }

    public DeveloperOptionsItem(long mobileConfigSpecifier) {
        this.mobileConfigSpecifier = mobileConfigSpecifier;
        this.universalName = "";
        this.paramName = "";

        this.universalId = this.getUniversalId(mobileConfigSpecifier);
        this.paramId = this.getParamId(mobileConfigSpecifier);
    }

    private Class<?> getUniversalIdHelperClass() throws Exception {
        Class<?> cached = universalIdHelperClassCache;
        if (cached != null) return cached;

        Class<?> resolved = Class.forName("X.0B3D");
        universalIdHelperClassCache = resolved;
        return resolved;
    }

    public String getUniversalId(long mobileConfigSpecifier) {
        try {
            Class<?> universalIdHelperClass = this.getUniversalIdHelperClass();
            java.lang.reflect.Method method = universalIdHelperMethodCache;
            if (method == null || method.getDeclaringClass() != universalIdHelperClass) {
                try {
                    method = universalIdHelperClass.getMethod("A00", long.class);
                } catch (NoSuchMethodException ignored) {
                    method = universalIdHelperClass.getDeclaredMethod("A00", long.class);
                    method.setAccessible(true);
                }
                universalIdHelperMethodCache = method;
            }
            int universalId = (int) method.invoke(null, mobileConfigSpecifier);
            return Integer.toString(universalId);
        } catch (Exception e){
            PikoUtils.logger(e);
        }
        return "0";
    }

    public String getParamId(long mobileConfigSpecifier) {
        try{
            long shifted = mobileConfigSpecifier >>> 16;
            boolean flag = ((mobileConfigSpecifier >>> 62) & 1L) == 1L;
            long paramId = flag ? (shifted & 0xffffL) : (shifted & 0xfffL);
            return Long.toString(paramId);
        } catch (Exception e){
            PikoUtils.logger(e);
        }
        return "0";
    }

    public long getMobileConfigSpecifier() {
        return mobileConfigSpecifier;
    }

    public void setMobileConfigSpecifier(long mobileConfigSpecifier) {
        this.mobileConfigSpecifier = mobileConfigSpecifier;
    }

    public String getUniversalName() {
        return universalName;
    }

    public void setUniversalName(String universalName) {
        this.universalName = universalName;
    }

    public String getParamName() {
        return paramName;
    }

    public void setParamName(String paramName) {
        this.paramName = paramName;
    }

    public String getUniversalId() {
        return universalId;
    }

    public void setUniversalId(String universalId) {
        this.universalId = universalId;
    }

    public String getParamId() {
        return paramId;
    }

    public void setParamId(String paramId) {
        this.paramId = paramId;
    }

    public String getConfigId(){
        return this.getUniversalId() + "::" + this.getParamId();
    }

    @java.lang.Override
    public java.lang.String toString() {
        return "DeveloperOptionsItem{" +
                "mobileConfigSpecifier=" + mobileConfigSpecifier +
                ", universalName='" + universalName + '\'' +
                ", paramName='" + paramName + '\'' +
                ", universalId='" + universalId + '\'' +
                ", paramId='" + paramId + '\'' +
                '}';
    }
}
