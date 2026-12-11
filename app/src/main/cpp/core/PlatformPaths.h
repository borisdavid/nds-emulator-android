/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

#pragma once

#include <string>

namespace ndsemu
{
// Directory used by melonDS for "local" files (relative paths).
void SetDataDirectory(const std::string& dir);
}
