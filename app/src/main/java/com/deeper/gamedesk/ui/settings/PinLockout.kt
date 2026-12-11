package com.deeper.gamedesk.ui.settings

/**
 * The lockout throttle moved to the data layer (data.auth) so the staff
 * activation and owner-recovery flows share the lock screen's brute-force
 * policy and counters. This alias keeps existing UI references working.
 */
typealias PinLockout = com.deeper.gamedesk.data.auth.PinLockout
