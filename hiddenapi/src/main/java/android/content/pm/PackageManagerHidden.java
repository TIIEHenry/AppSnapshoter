/*
 * Copyright (C) 2006 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.content.pm;

import android.content.Intent;
import android.os.UserHandle;

import java.util.List;

import dev.rikka.tools.refine.RefineAs;

/**
 * Class for retrieving various kinds of information related to the application
 * packages that are currently installed on the device.
 * <p>
 * You can find this class through {@link Context#getPackageManager}.
 */
@RefineAs(PackageManager.class)
public class PackageManagerHidden {
    public List<PackageInfo> getInstalledPackagesAsUser(int flags, int userId) {
        throw new RuntimeException("Stub!");
    }

    public PackageInfo getPackageInfoAsUser(String packageName, int flags, int userId) {
        throw new RuntimeException("Stub!");
    }

    public ApplicationInfo getApplicationInfoAsUser(String packageName, int flags, int userId) {
        throw new RuntimeException("Stub!");
    }

    /** API 28 and 36: `queryIntentActivitiesAsUser(Intent, int, int)`. */
    public List<ResolveInfo> queryIntentActivitiesAsUser(Intent intent, int flags, int userId) {
        throw new RuntimeException("Stub!");
    }

    public void grantRuntimePermission(String packageName, String permissionName, UserHandle user) {
        throw new RuntimeException("Stub!");
    }

    public void revokeRuntimePermission(String packageName, String permissionName, UserHandle user) {
        throw new RuntimeException("Stub!");
    }

    public int getPermissionFlags(String permissionName, String packageName, UserHandle user) {
        throw new RuntimeException("Stub!");
    }

    public void updatePermissionFlags(String permissionName, String packageName, int flagMask, int flagValues, UserHandle user) {
        throw new RuntimeException("Stub!");
    }
}

// https://cs.android.com/android/platform/superproject/+/android-7.0.0_r36:frameworks/base/core/java/android/content/pm/PackageManager.java