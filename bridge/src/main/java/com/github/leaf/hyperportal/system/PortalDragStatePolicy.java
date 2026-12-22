// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

/** Keeps legacy app-local hot-zone hints from overriding WMS dual-edge state. */
final class PortalDragStatePolicy {
    private PortalDragStatePolicy() {}

    static boolean accepts(String configuredPosition, int state, boolean hasActiveEdge) {
        // End/cancel notifications remain valid from all existing observers.
        // Even an unresolved WMS edge has an explicit (empty) active_edge extra.
        return !"both".equals(configuredPosition) || state <= 0 || hasActiveEdge;
    }
}
