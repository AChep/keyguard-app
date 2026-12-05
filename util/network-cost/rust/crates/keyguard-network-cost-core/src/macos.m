#import <Foundation/Foundation.h>
#import <Network/Network.h>
#include <dispatch/dispatch.h>
#include <stdatomic.h>
#include <stdint.h>

typedef void (*kg_nc_listener_t)(void);

// Bits of the latest path: 1 satisfied, 2 expensive, 4 constrained.
// -1 until the first update.
static _Atomic int32_t latestPath = -1;

// Called after each update, once the new path is stored.
static _Atomic(kg_nc_listener_t) listener = NULL;

API_AVAILABLE(macos(10.15))
static int32_t kg_nc_path_bits(nw_path_t path) {
    int32_t bits = 0;
    if (nw_path_get_status(path) == nw_path_status_satisfied) bits |= 1;
    if (nw_path_is_expensive(path)) bits |= 2;
    if (nw_path_is_constrained(path)) bits |= 4;
    return bits;
}

// Starts one monitor for the process. The group stays entered until the first update.
API_AVAILABLE(macos(10.15))
static dispatch_group_t kg_nc_start(dispatch_time_t *deadline) {
    static dispatch_once_t once;
    static dispatch_group_t firstUpdate;
    static dispatch_time_t firstDeadline;
    static nw_path_monitor_t monitor;
    dispatch_once(&once, ^{
        firstUpdate = dispatch_group_create();
        dispatch_group_enter(firstUpdate);
        dispatch_queue_t queue = dispatch_queue_create("com.artemchep.keyguard.network-cost", DISPATCH_QUEUE_SERIAL);
        monitor = nw_path_monitor_create();
        nw_path_monitor_set_queue(monitor, queue);
        nw_path_monitor_set_update_handler(monitor, ^(nw_path_t path) {
            // Updates arrive on one serial queue, so only the first one sees -1.
            if (atomic_exchange(&latestPath, kg_nc_path_bits(path)) == -1) {
                dispatch_group_leave(firstUpdate);
            }
            // After leaving the group: the listener queries, which waits for the first update.
            kg_nc_listener_t notify = atomic_load(&listener);
            if (notify != NULL) notify();
        });
        firstDeadline = dispatch_time(DISPATCH_TIME_NOW, NSEC_PER_SEC);
        nw_path_monitor_start(monitor);
    });
    *deadline = firstDeadline;
    return firstUpdate;
}

// Returns the latest path bits, or -1 when there is none yet. Queries in the first
// second after the monitor starts wait for its first update.
__attribute__((visibility("hidden"))) int32_t kg_nc_macos_path(void) {
    if (@available(macOS 10.15, *)) {
        dispatch_time_t deadline;
        dispatch_group_t firstUpdate = kg_nc_start(&deadline);
        dispatch_group_wait(firstUpdate, deadline);
        return atomic_load(&latestPath);
    }
    return -1;
}

// Sets the function called on the monitor's queue after each path update.
__attribute__((visibility("hidden"))) void kg_nc_macos_listen(kg_nc_listener_t notify) {
    atomic_store(&listener, notify);
}
