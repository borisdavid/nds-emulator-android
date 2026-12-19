/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

#pragma once

#include <vector>

namespace ndsemu
{
/// Kernel thread ids of the threads melonDS started itself (the threaded 3D
/// renderer), so the app can include them in its CPU performance hints.
std::vector<int> WorkerThreadIds();
}
