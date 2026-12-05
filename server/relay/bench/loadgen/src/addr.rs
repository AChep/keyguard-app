//! Synthetic client addresses. The relay keys its limits by the address in
//! `X-Forwarded-For` (with `TRUST_PROXY` set to the generator), and its queue quotas by
//! the address's IPv4 /24.

use std::net::Ipv4Addr;

/// The address of device `index`: `per_ip` devices share an address, `per_net`
/// addresses share a /24. Networks are numbered from 10.0.0.0/24 upwards.
pub fn of(index: u32, per_ip: u32, per_net: u32) -> Ipv4Addr {
    let address = index / per_ip.max(1);
    let per_net = per_net.clamp(1, 254);
    let network = address / per_net;
    let host = (address % per_net) + 1;
    let [_, a, b, c] = network.to_be_bytes();
    Ipv4Addr::new(10u8.wrapping_add(a), b, c, host as u8)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn devices_share_addresses_and_networks_as_asked() {
        assert_eq!(of(0, 1, 1), Ipv4Addr::new(10, 0, 0, 1));
        assert_eq!(of(1, 1, 1), Ipv4Addr::new(10, 0, 1, 1));
        assert_eq!(of(1, 2, 1), Ipv4Addr::new(10, 0, 0, 1));
        assert_eq!(of(3, 1, 4), Ipv4Addr::new(10, 0, 0, 4));
        assert_eq!(of(4, 1, 4), Ipv4Addr::new(10, 0, 1, 1));
        assert_eq!(of(65_536, 1, 1), Ipv4Addr::new(11, 0, 0, 1));
    }
}
