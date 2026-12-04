//! Windows: the machine-wide internet cost from the Network List Manager, and its
//! `INetworkCostManagerEvents`.
use crate::{Cost, Shared, connection_cost, windows_cost};
use std::sync::Arc;
use std::sync::mpsc::{self, Receiver, Sender};
use windows::Win32::Foundation::RPC_E_CHANGED_MODE;
use windows::Win32::Networking::NetworkListManager::{
    INetworkCostManager, INetworkCostManagerEvents, INetworkCostManagerEvents_Impl,
    NLM_CONNECTION_COST_FIXED, NLM_CONNECTION_COST_OVERDATALIMIT, NLM_CONNECTION_COST_ROAMING,
    NLM_CONNECTION_COST_UNRESTRICTED, NLM_CONNECTION_COST_VARIABLE, NLM_SOCKADDR,
    NetworkListManager,
};
use windows::Win32::System::Com::{
    CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize,
    IConnectionPoint, IConnectionPointContainer,
};
use windows::core::{Interface, implement};

const _: () = {
    assert!(NLM_CONNECTION_COST_UNRESTRICTED.0 as u32 == connection_cost::UNRESTRICTED);
    assert!(NLM_CONNECTION_COST_FIXED.0 as u32 == connection_cost::FIXED);
    assert!(NLM_CONNECTION_COST_VARIABLE.0 as u32 == connection_cost::VARIABLE);
    assert!(NLM_CONNECTION_COST_OVERDATALIMIT.0 as u32 == connection_cost::OVER_DATA_LIMIT);
    assert!(NLM_CONNECTION_COST_ROAMING.0 as u32 == connection_cost::ROAMING);
};

/// The JVM calls from any thread, so each query joins the MTA for its duration.
struct Apartment(bool);
impl Apartment {
    fn enter() -> windows::core::Result<Self> {
        // SAFETY: Initializes the calling thread; the guard balances successful calls.
        match unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) }.ok() {
            Ok(()) => Ok(Self(true)),
            // A single-threaded apartment can query as well.
            Err(error) if error.code() == RPC_E_CHANGED_MODE => Ok(Self(false)),
            Err(error) => Err(error),
        }
    }
}
impl Drop for Apartment {
    fn drop(&mut self) {
        if self.0 {
            // SAFETY: Exactly balances this guard's successful CoInitializeEx.
            unsafe { CoUninitialize() };
        }
    }
}

fn manager() -> windows::core::Result<INetworkCostManager> {
    // SAFETY: The caller's apartment guard initialized COM on this thread.
    unsafe { CoCreateInstance(&NetworkListManager, None, CLSCTX_ALL) }
}

pub(crate) fn query() -> Cost {
    let Ok(_apartment) = Apartment::enter() else {
        return Cost::Unknown;
    };
    read().map_or(Cost::Unknown, windows_cost)
}

fn read() -> windows::core::Result<u32> {
    let mut cost = 0;
    // SAFETY: `cost` outlives the call; a null destination asks for the machine-wide cost.
    unsafe { manager()?.GetCost(&mut cost, std::ptr::null()) }?;
    Ok(cost)
}

enum Signal {
    Changed,
    Stop,
}

/// Ends the event thread when dropped.
pub(crate) struct Events(Sender<Signal>);

impl Drop for Events {
    fn drop(&mut self) {
        // The thread may have ended already, when the subscription failed.
        let _ = self.0.send(Signal::Stop);
    }
}

pub(crate) fn listen(shared: &Arc<Shared>) -> Option<Events> {
    let (sender, signals) = mpsc::channel();
    let sink = sender.clone();
    let shared = shared.clone();
    std::thread::Builder::new()
        .name("keyguard-network-cost".into())
        .spawn(move || watch(&shared, &signals, sink))
        .ok()?;
    Some(Events(sender))
}

/// Queries again on each notification until stopped. Without a subscription it ends.
fn watch(shared: &Shared, signals: &Receiver<Signal>, sink: Sender<Signal>) {
    let Ok(_apartment) = Apartment::enter() else {
        return;
    };
    let Ok(_subscription) = Subscription::advise(sink) else {
        return;
    };
    // A change between the monitor's first query and the subscription is not lost.
    shared.refresh();
    while let Ok(Signal::Changed) = signals.recv() {
        // One change often fires both events: a burst already queued queries once.
        loop {
            match signals.try_recv() {
                Ok(Signal::Changed) => {}
                Ok(Signal::Stop) => return,
                Err(_) => break,
            }
        }
        shared.refresh();
    }
}

/// Unadvises when dropped, before the apartment guard uninitializes COM.
struct Subscription {
    point: IConnectionPoint,
    cookie: u32,
    // Kept so the connection point's container lives as long as the subscription.
    _manager: INetworkCostManager,
}

impl Subscription {
    fn advise(signals: Sender<Signal>) -> windows::core::Result<Self> {
        let manager = manager()?;
        let container: IConnectionPointContainer = manager.cast()?;
        // SAFETY: The IID is a valid static GUID for the duration of the call.
        let point = unsafe { container.FindConnectionPoint(&INetworkCostManagerEvents::IID) }?;
        let sink: INetworkCostManagerEvents = Sink(signals).into();
        // SAFETY: `sink` is a live COM object; the connection point keeps its own reference.
        let cookie = unsafe { point.Advise(&sink) }?;
        Ok(Self {
            point,
            cookie,
            _manager: manager,
        })
    }
}

impl Drop for Subscription {
    fn drop(&mut self) {
        // SAFETY: The cookie came from this connection point's successful Advise.
        let _ = unsafe { self.point.Unadvise(self.cookie) };
    }
}

/// Called on a thread of the MTA, so it only signals the event thread.
#[implement(INetworkCostManagerEvents)]
struct Sink(Sender<Signal>);

impl INetworkCostManagerEvents_Impl for Sink_Impl {
    fn CostChanged(
        &self,
        _cost: u32,
        destination: *const NLM_SOCKADDR,
    ) -> windows::core::Result<()> {
        // A destination names one address; null is the machine-wide cost.
        if destination.is_null() {
            let _ = self.0.send(Signal::Changed);
        }
        Ok(())
    }

    fn DataPlanStatusChanged(
        &self,
        _destination: *const NLM_SOCKADDR,
    ) -> windows::core::Result<()> {
        let _ = self.0.send(Signal::Changed);
        Ok(())
    }
}
