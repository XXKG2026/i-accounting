package com.qinkun.accountbook.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A persisted alias for an observed event or an explicit order, committed with its transaction. */
@Entity(
    tableName = "capture_identities",
    foreignKeys = [ForeignKey(entity = Transaction::class, parentColumns = ["id"],
        childColumns = ["transactionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("transactionId")],
)
data class CaptureIdentity(@PrimaryKey val identity: String, val transactionId: Long)
