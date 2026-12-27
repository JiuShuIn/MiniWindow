package com.jiushuin.miniwindow.platform

import android.os.Parcel
import android.os.UserHandle

/** Read a profile id through the public Parcelable contract, without private members. */
internal fun UserHandle.profileId(): Int {
    val parcel = Parcel.obtain()
    return try {
        writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        val id = parcel.readInt()
        if (id in 0..21474 && UserHandle.getUserHandleForUid(id * 100000) == this) id else -1
    } finally {
        parcel.recycle()
    }
}
