package com.aliothmoon.maafw.remote.vdm;

import android.os.IBinder;
import android.os.IInterface;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * VDM 专用服务入口。独立于 {@code third.wrappers.ServiceManager}，避免 VDM 模块
 * 和旧的虚拟屏/显示封装互相牵连。
 */
final class VdmServiceManager {

    private static final Method GET_SERVICE_METHOD;

    static {
        try {
            GET_SERVICE_METHOD = Class.forName("android.os.ServiceManager")
                    .getDeclaredMethod("getService", String.class);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static VirtualDeviceManager virtualDeviceManager;
    private static CompanionDeviceManager companionDeviceManager;

    private VdmServiceManager() {
    }

    static IInterface getService(String service, String type) {
        try {
            IBinder binder = (IBinder) GET_SERVICE_METHOD.invoke(null, service);
            if (binder == null) {
                return null;
            }
            Method asInterface = Class.forName(type + "$Stub").getMethod("asInterface", IBinder.class);
            return (IInterface) asInterface.invoke(null, binder);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    static boolean hasService(String service) {
        try {
            return GET_SERVICE_METHOD.invoke(null, service) != null;
        } catch (Exception e) {
            return false;
        }
    }

    static synchronized VirtualDeviceManager getVirtualDeviceManager() {
        if (virtualDeviceManager == null) {
            virtualDeviceManager = VirtualDeviceManager.create();
        }
        return virtualDeviceManager;
    }

    static synchronized CompanionDeviceManager getCompanionDeviceManager() {
        if (companionDeviceManager == null) {
            companionDeviceManager = CompanionDeviceManager.create();
        }
        return companionDeviceManager;
    }

    static boolean hasVdmServices() {
        return hasService("virtualdevice") && hasService("companiondevice");
    }

    /** 去掉反射的一层包装，让 SecurityException 原样抛给调用方，方便定位权限问题。 */
    static RuntimeException unwrap(InvocationTargetException e) throws InvocationTargetException {
        Throwable cause = e.getTargetException();
        if (cause instanceof RuntimeException) {
            throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        throw e;
    }
}
