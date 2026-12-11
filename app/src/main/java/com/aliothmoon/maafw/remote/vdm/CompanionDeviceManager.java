package com.aliothmoon.maafw.remote.vdm;

import android.companion.AssociationInfo;
import android.os.IInterface;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/** 读取 shell 的 companion association；VDM 模块专用。 */
final class CompanionDeviceManager {

    private final IInterface manager;
    private Method getAssociationsMethod;

    private CompanionDeviceManager(IInterface manager) {
        this.manager = manager;
    }

    static CompanionDeviceManager create() {
        IInterface manager = VdmServiceManager.getService(
                "companiondevice", "android.companion.ICompanionDeviceManager");
        if (manager == null) {
            throw new IllegalStateException("companiondevice service unavailable");
        }
        return new CompanionDeviceManager(manager);
    }

    private Method getGetAssociationsMethod() throws NoSuchMethodException {
        if (getAssociationsMethod == null) {
            getAssociationsMethod = manager.getClass().getMethod("getAssociations", String.class, int.class);
        }
        return getAssociationsMethod;
    }

    @SuppressWarnings("unchecked")
    List<AssociationInfo> getAssociations(String packageName, int userId) throws ReflectiveOperationException {
        try {
            return (List<AssociationInfo>) getGetAssociationsMethod().invoke(manager, packageName, userId);
        } catch (InvocationTargetException e) {
            throw VdmServiceManager.unwrap(e);
        }
    }
}
