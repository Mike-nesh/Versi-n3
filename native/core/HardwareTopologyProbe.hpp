#pragma once
#include "core/ISubsystem.hpp"

namespace gb::core {

class HardwareTopologyProbe final {
public:
    [[nodiscard]] HardwareTopologySnapshot probe() const;
};

}
