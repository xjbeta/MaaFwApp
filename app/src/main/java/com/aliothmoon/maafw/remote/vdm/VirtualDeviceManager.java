package com.aliothmoon.maafw.remote.vdm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.os.IInterface;

import com.aliothmoon.maafw.third.FakeContext;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 反射包一层 SystemApi 的 {@code android.companion.virtual.VirtualDeviceManager}。
 * 只实现 MaaEnd 需要的 create / createDisplay / close，不保留权限降档和剪贴板策略。
 */
@SuppressLint("PrivateApi,DiscouragedPrivateApi")
final class VirtualDeviceManager {

    private static final int LOCK_STATE_ALWAYS_UNLOCKED = 1;

    private final Object manager;
    private final Constructor<?> paramsBuilderCtor;
    private final Method setLockStateMethod;
    private final Method buildParamsMethod;
    private final Method createVirtualDeviceMethod;
    private final Method createVirtualDisplayMethod;
    private final Method closeMethod;

    private VirtualDeviceManager(Object manager) throws ReflectiveOperationException {
        this.manager = manager;
        Class<?> paramsClass = Class.forName("android.companion.virtual.VirtualDeviceParams");
        Class<?> builderClass = Class.forName("android.companion.virtual.VirtualDeviceParams$Builder");
        Class<?> deviceClass = Class.forName("android.companion.virtual.VirtualDeviceManager$VirtualDevice");
        paramsBuilderCtor = builderClass.getConstructor();
        setLockStateMethod = builderClass.getMethod("setLockState", int.class);
        buildParamsMethod = builderClass.getMethod("build");
        createVirtualDeviceMethod = manager.getClass().getMethod("createVirtualDevice", int.class, paramsClass);
        createVirtualDisplayMethod = deviceClass.getMethod(
                "createVirtualDisplay", VirtualDisplayConfig.class, java.util.concurrent.Executor.class,
                VirtualDisplay.Callback.class);
        closeMethod = deviceClass.getMethod("close");
    }

    static VirtualDeviceManager create() {
        try {
            IInterface service = VdmServiceManager.getService(
                    "virtualdevice", "android.companion.virtual.IVirtualDeviceManager");
            if (service == null) {
                throw new IllegalStateException("virtualdevice service unavailable");
            }
            Class<?> aidlClass = Class.forName("android.companion.virtual.IVirtualDeviceManager");
            Constructor<?> ctor = Class.forName("android.companion.virtual.VirtualDeviceManager")
                    .getDeclaredConstructor(aidlClass, Context.class);
            ctor.setAccessible(true);
            return new VirtualDeviceManager(ctor.newInstance(service, FakeContext.get()));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    VirtualDevice createVirtualDevice(int associationId, boolean alwaysUnlocked)
            throws ReflectiveOperationException {
        try {
            Object builder = paramsBuilderCtor.newInstance();
            if (alwaysUnlocked) {
                setLockStateMethod.invoke(builder, LOCK_STATE_ALWAYS_UNLOCKED);
            }
            Object params = buildParamsMethod.invoke(builder);
            Object device = createVirtualDeviceMethod.invoke(manager, associationId, params);
            if (device == null) {
                throw new IllegalStateException("VDM returned no virtual device");
            }
            return new VirtualDevice(device, createVirtualDisplayMethod, closeMethod);
        } catch (InvocationTargetException e) {
            throw VdmServiceManager.unwrap(e);
        }
    }

    static final class VirtualDevice {
        private final Object device;
        private final Method createVirtualDisplayMethod;
        private final Method closeMethod;

        private VirtualDevice(Object device, Method createVirtualDisplayMethod, Method closeMethod) {
            this.device = device;
            this.createVirtualDisplayMethod = createVirtualDisplayMethod;
            this.closeMethod = closeMethod;
        }

        VirtualDisplay createVirtualDisplay(VirtualDisplayConfig config)
                throws ReflectiveOperationException {
            try {
                VirtualDisplay display = (VirtualDisplay) createVirtualDisplayMethod.invoke(
                        device, config, null, null);
                if (display == null) {
                    throw new IllegalStateException("VDM returned no display");
                }
                return display;
            } catch (InvocationTargetException e) {
                throw VdmServiceManager.unwrap(e);
            }
        }

        void close() throws ReflectiveOperationException {
            try {
                closeMethod.invoke(device);
            } catch (InvocationTargetException e) {
                throw VdmServiceManager.unwrap(e);
            }
        }
    }
}
