#include "subsystems/12_adaptive_daemon/drivers/NnapiRuntimeDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <dlfcn.h>
#include <string>
#include <utility>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

namespace gamebooster::native {
namespace {

struct NeuralModel;
struct NeuralCompilation;
struct NeuralExecution;
struct NeuralEvent;

struct NeuralOperandType {
    std::int32_t type{};
    std::uint32_t dimensionCount{};
    const std::uint32_t* dimensions{};
    float scale{};
    std::int32_t zeroPoint{};
};

struct NnapiSymbols final {
    using ModelCreate = int (*)(NeuralModel**);
    using ModelOperand = int (*)(NeuralModel*, const NeuralOperandType*);
    using ModelConstant = int (*)(NeuralModel*, std::int32_t, const void*, std::size_t);
    using ModelOperation = int (*)(NeuralModel*, std::int32_t, std::uint32_t,
                                   const std::uint32_t*, std::uint32_t,
                                   const std::uint32_t*);
    using ModelInputs = int (*)(NeuralModel*, std::uint32_t, const std::uint32_t*,
                                std::uint32_t, const std::uint32_t*);
    using ModelFinish = int (*)(NeuralModel*);
    using ModelFree = void (*)(NeuralModel*);
    using CompilationCreate = int (*)(NeuralModel*, NeuralCompilation**);
    using CompilationFinish = int (*)(NeuralCompilation*);
    using CompilationFree = void (*)(NeuralCompilation*);
    using ExecutionCreate = int (*)(NeuralCompilation*, NeuralExecution**);
    using ExecutionBuffer = int (*)(NeuralExecution*, std::int32_t,
                                     const NeuralOperandType*, const void*,
                                     std::size_t);
    using ExecutionOutput = int (*)(NeuralExecution*, std::int32_t,
                                     const NeuralOperandType*, void*, std::size_t);
    using ExecutionStart = int (*)(NeuralExecution*, NeuralEvent**);
    using ExecutionFree = void (*)(NeuralExecution*);
    using EventWait = int (*)(NeuralEvent*);
    using EventFree = void (*)(NeuralEvent*);

    void* library{};
    ModelCreate createModel{};
    ModelOperand addOperand{};
    ModelConstant setConstant{};
    ModelOperation addOperation{};
    ModelInputs setInputsAndOutputs{};
    ModelFinish finishModel{};
    ModelFree freeModel{};
    CompilationCreate createCompilation{};
    CompilationFinish finishCompilation{};
    CompilationFree freeCompilation{};
    ExecutionCreate createExecution{};
    ExecutionBuffer setInput{};
    ExecutionOutput setOutput{};
    ExecutionStart startCompute{};
    ExecutionFree freeExecution{};
    EventWait waitEvent{};
    EventFree freeEvent{};

    NnapiSymbols() {
        library = ::dlopen("libneuralnetworks.so", RTLD_NOW | RTLD_LOCAL);
        if (!library) return;
        createModel = resolve<ModelCreate>("ANeuralNetworksModel_create");
        addOperand = resolve<ModelOperand>("ANeuralNetworksModel_addOperand");
        setConstant = resolve<ModelConstant>("ANeuralNetworksModel_setOperandValue");
        addOperation = resolve<ModelOperation>("ANeuralNetworksModel_addOperation");
        setInputsAndOutputs = resolve<ModelInputs>(
            "ANeuralNetworksModel_identifyInputsAndOutputs");
        finishModel = resolve<ModelFinish>("ANeuralNetworksModel_finish");
        freeModel = resolve<ModelFree>("ANeuralNetworksModel_free");
        createCompilation = resolve<CompilationCreate>(
            "ANeuralNetworksCompilation_create");
        finishCompilation = resolve<CompilationFinish>(
            "ANeuralNetworksCompilation_finish");
        freeCompilation = resolve<CompilationFree>(
            "ANeuralNetworksCompilation_free");
        createExecution = resolve<ExecutionCreate>(
            "ANeuralNetworksExecution_create");
        setInput = resolve<ExecutionBuffer>("ANeuralNetworksExecution_setInput");
        setOutput = resolve<ExecutionOutput>("ANeuralNetworksExecution_setOutput");
        startCompute = resolve<ExecutionStart>(
            "ANeuralNetworksExecution_startCompute");
        freeExecution = resolve<ExecutionFree>("ANeuralNetworksExecution_free");
        waitEvent = resolve<EventWait>("ANeuralNetworksEvent_wait");
        freeEvent = resolve<EventFree>("ANeuralNetworksEvent_free");
    }

    ~NnapiSymbols() {
        if (library) ::dlclose(library);
    }

    NnapiSymbols(const NnapiSymbols&) = delete;
    NnapiSymbols& operator=(const NnapiSymbols&) = delete;

    template <typename Function>
    [[nodiscard]] Function resolve(const char* name) const noexcept {
        return library ? reinterpret_cast<Function>(
            ::dlsym(library, name)) : nullptr;
    }

    [[nodiscard]] bool complete() const noexcept {
        return library && createModel && addOperand && setConstant &&
            addOperation && setInputsAndOutputs && finishModel &&
            freeModel && createCompilation && finishCompilation &&
            freeCompilation && createExecution && setInput &&
            setOutput && startCompute && freeExecution &&
            waitEvent && freeEvent;
    }
};

struct InferenceSession final {
    const NnapiSymbols& symbols;
    NeuralModel* model{};
    NeuralCompilation* compilation{};
    NeuralExecution* execution{};
    NeuralEvent* event{};

    ~InferenceSession() {
        if (event) symbols.freeEvent(event);
        if (execution) symbols.freeExecution(execution);
        if (compilation) symbols.freeCompilation(compilation);
        if (model) symbols.freeModel(model);
    }

    InferenceSession(const NnapiSymbols& library) : symbols(library) {}
    InferenceSession(const InferenceSession&) = delete;
    InferenceSession& operator=(const InferenceSession&) = delete;
};

std::uint32_t readApiLevel() noexcept {
#ifdef __ANDROID__
    std::array<char, PROP_VALUE_MAX> text{};
    if (__system_property_get("ro.build.version.sdk", text.data()) <= 0)
        return 0;
    std::uint64_t result{};
    if (!gb::core::SafeStringOps::parseUnsigned(text.data(), result) ||
        result > 1000) return 0;
    return static_cast<std::uint32_t>(result);
#else
    return 0;
#endif
}

}

NnapiRuntimeCapability NnapiRuntimeDriver::inspect() const noexcept {
    NnapiRuntimeCapability result;
    result.androidApi = readApiLevel();
    if (result.androidApi < 27) {
        result.limitation = "NNAPI requires Android API 27 or newer";
        return result;
    }
    NnapiSymbols symbols;
    result.libraryAvailable = symbols.library != nullptr;
    result.requiredSymbolsAvailable = symbols.complete();
    result.runtimeEligible = result.libraryAvailable &&
                             result.requiredSymbolsAvailable;
    if (!result.libraryAvailable)
        result.limitation = "NNAPI shared library is unavailable";
    else if (!result.requiredSymbolsAvailable)
        result.limitation = "Required NNAPI functions are missing";
    return result;
}

bool NnapiRuntimeDriver::isAvailable() const noexcept {
    return inspect().runtimeEligible;
}

std::optional<std::vector<float>> NnapiRuntimeDriver::infer(
    const std::vector<float>& input) const {
    if (input.size() != 4 || readApiLevel() < 27)
        return std::nullopt;
    for (const float sample : input) {
        if (!std::isfinite(sample) ||
            sample < -30.0F || sample > 130.0F)
            return std::nullopt;
    }

    NnapiSymbols symbols;
    if (!symbols.complete()) return std::nullopt;
    InferenceSession session(symbols);

    constexpr std::int32_t tensorFloat = 3;
    constexpr std::int32_t scalarInt = 1;
    constexpr std::int32_t fullyConnected = 9;
    constexpr std::array<std::uint32_t, 2> sampleShape{1, 4};
    constexpr std::array<std::uint32_t, 2> weightShape{1, 4};
    constexpr std::array<std::uint32_t, 1> biasShape{1};
    constexpr std::array<std::uint32_t, 2> outputShape{1, 1};
    constexpr std::array<float, 4> weights{0.0F, 0.0F, -0.5F, 1.5F};
    constexpr float bias = 0.0F;
    constexpr std::int32_t noActivation = 0;
    const NeuralOperandType dataType{
        tensorFloat, 2, sampleShape.data(), 0.0F, 0};
    const NeuralOperandType weightType{
        tensorFloat, 2, weightShape.data(), 0.0F, 0};
    const NeuralOperandType biasType{
        tensorFloat, 1, biasShape.data(), 0.0F, 0};
    const NeuralOperandType activationType{
        scalarInt, 0, nullptr, 0.0F, 0};
    const NeuralOperandType resultType{
        tensorFloat, 2, outputShape.data(), 0.0F, 0};

    if (symbols.createModel(&session.model) != 0 ||
        symbols.addOperand(session.model, &dataType) != 0 ||
        symbols.addOperand(session.model, &weightType) != 0 ||
        symbols.addOperand(session.model, &biasType) != 0 ||
        symbols.addOperand(session.model, &activationType) != 0 ||
        symbols.addOperand(session.model, &resultType) != 0)
        return std::nullopt;

    constexpr std::array<std::uint32_t, 4> operationInputs{0, 1, 2, 3};
    constexpr std::array<std::uint32_t, 1> operationOutputs{4};
    constexpr std::array<std::uint32_t, 1> modelInputs{0};
    constexpr std::array<std::uint32_t, 1> modelOutputs{4};

    if (symbols.setConstant(
            session.model, 1, weights.data(), sizeof(weights)) != 0 ||
        symbols.setConstant(
            session.model, 2, &bias, sizeof(bias)) != 0 ||
        symbols.setConstant(
            session.model, 3, &noActivation, sizeof(noActivation)) != 0 ||
        symbols.addOperation(
            session.model, fullyConnected,
            static_cast<std::uint32_t>(operationInputs.size()),
            operationInputs.data(),
            static_cast<std::uint32_t>(operationOutputs.size()),
            operationOutputs.data()) != 0 ||
        symbols.setInputsAndOutputs(
            session.model, 1, modelInputs.data(), 1, modelOutputs.data()) != 0 ||
        symbols.finishModel(session.model) != 0 ||
        symbols.createCompilation(session.model, &session.compilation) != 0 ||
        symbols.finishCompilation(session.compilation) != 0 ||
        symbols.createExecution(session.compilation, &session.execution) != 0)
        return std::nullopt;

    float prediction{};
    if (symbols.setInput(
            session.execution, 0, nullptr, input.data(),
            input.size() * sizeof(float)) != 0 ||
        symbols.setOutput(
            session.execution, 0, nullptr, &prediction,
            sizeof(prediction)) != 0 ||
        symbols.startCompute(session.execution, &session.event) != 0 ||
        !session.event ||
        symbols.waitEvent(session.event) != 0 ||
        !std::isfinite(prediction) ||
        prediction < -30.0F || prediction > 130.0F)
        return std::nullopt;

    return std::vector<float>{prediction};
}

}
