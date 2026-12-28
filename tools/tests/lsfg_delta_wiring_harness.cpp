/* The LSFG 3.1 chain as it is, on a GPU that only records which images each shader reads and writes. */
#include <array>
#include <cassert>
#include <cstdint>
#include <cstdlib>
#include <map>
#include <set>
#include <vector>

#include "lsfg_chain.hpp"
#include "lsfg_shaders.hpp"

using namespace lsfg;

LsfgVkDispatch vkd;

namespace lsfg {
LsfgShaders::~LsfgShaders() = default;
VkShaderModule LsfgShaders::Get(uint32_t id) const { return (VkShaderModule)(uintptr_t)id; }
}

namespace {

template <typename T> uint64_t key(T handle) { return (uint64_t)(uintptr_t)handle; }

struct Bindings {
    std::map<uint32_t, uint64_t> sampled, storage;
    uint64_t uniform{};
};

struct Step {
    uint32_t shader;
    std::vector<uint64_t> in, out;
    uint32_t firstIterS;
};

uintptr_t next = 0x1000;
std::map<uint64_t, uint64_t> viewImage;
std::map<uint64_t, uint32_t> pipelineShader;
std::map<uint64_t, Bindings> sets;
std::map<uint64_t, std::vector<uint32_t>> memory;
std::map<uint64_t, uint64_t> bufferMemory;
std::set<uint64_t> unsynced, pendingReads;
std::vector<Step> steps;
uint64_t pipeline, set;

template <typename T> VkResult make(T* out) {
    *out = (T)(next += 0x10);
    return VK_SUCCESS;
}

std::vector<uint64_t> values(const std::map<uint32_t, uint64_t>& bindings) {
    std::vector<uint64_t> list;
    for (const auto& [binding, image] : bindings) list.push_back(image);
    return list;
}

#define DESTROY(name, type) vkd.Destroy##name = [](VkDevice, type, const VkAllocationCallbacks*) {}

void install() {
    vkd.CreateImage = [](VkDevice, const VkImageCreateInfo*, const VkAllocationCallbacks*, VkImage* o) { return make(o); };
    vkd.CreateImageView = [](VkDevice, const VkImageViewCreateInfo* ci, const VkAllocationCallbacks*, VkImageView* o) {
        make(o);
        viewImage[key(*o)] = key(ci->image);
        return VK_SUCCESS;
    };
    vkd.CreateBuffer = [](VkDevice, const VkBufferCreateInfo*, const VkAllocationCallbacks*, VkBuffer* o) { return make(o); };
    vkd.AllocateMemory = [](VkDevice, const VkMemoryAllocateInfo*, const VkAllocationCallbacks*, VkDeviceMemory* o) {
        make(o);
        memory[key(*o)].resize(64);
        return VK_SUCCESS;
    };
    vkd.BindBufferMemory = [](VkDevice, VkBuffer b, VkDeviceMemory m, VkDeviceSize) {
        bufferMemory[key(b)] = key(m);
        return VK_SUCCESS;
    };
    vkd.BindImageMemory = [](VkDevice, VkImage, VkDeviceMemory, VkDeviceSize) { return VK_SUCCESS; };
    vkd.MapMemory = [](VkDevice, VkDeviceMemory m, VkDeviceSize, VkDeviceSize, VkMemoryMapFlags, void** p) {
        *p = memory[key(m)].data();
        return VK_SUCCESS;
    };
    vkd.UnmapMemory = [](VkDevice, VkDeviceMemory) {};
    vkd.GetBufferMemoryRequirements = [](VkDevice, VkBuffer, VkMemoryRequirements* r) { *r = {256, 16, 1}; };
    vkd.GetImageMemoryRequirements = [](VkDevice, VkImage, VkMemoryRequirements* r) { *r = {256, 16, 1}; };
    vkd.GetPhysicalDeviceMemoryProperties = [](VkPhysicalDevice, VkPhysicalDeviceMemoryProperties* p) {
        *p = {};
        p->memoryTypeCount = p->memoryHeapCount = 1;
        p->memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                                          VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    };
    vkd.CreateSampler = [](VkDevice, const VkSamplerCreateInfo*, const VkAllocationCallbacks*, VkSampler* o) { return make(o); };
    vkd.CreateDescriptorPool = [](VkDevice, const VkDescriptorPoolCreateInfo*, const VkAllocationCallbacks*, VkDescriptorPool* o) { return make(o); };
    vkd.CreateDescriptorSetLayout = [](VkDevice, const VkDescriptorSetLayoutCreateInfo*, const VkAllocationCallbacks*, VkDescriptorSetLayout* o) { return make(o); };
    vkd.CreatePipelineLayout = [](VkDevice, const VkPipelineLayoutCreateInfo*, const VkAllocationCallbacks*, VkPipelineLayout* o) { return make(o); };
    vkd.CreateComputePipelines = [](VkDevice, VkPipelineCache, uint32_t, const VkComputePipelineCreateInfo* ci, const VkAllocationCallbacks*, VkPipeline* o) {
        make(o);
        pipelineShader[key(*o)] = (uint32_t)key(ci->stage.module);
        return VK_SUCCESS;
    };
    vkd.AllocateDescriptorSets = [](VkDevice, const VkDescriptorSetAllocateInfo* ai, VkDescriptorSet* o) {
        for (uint32_t i = 0; i < ai->descriptorSetCount; ++i) make(&o[i]);
        return VK_SUCCESS;
    };
    vkd.UpdateDescriptorSets = [](VkDevice, uint32_t n, const VkWriteDescriptorSet* w, uint32_t, const VkCopyDescriptorSet*) {
        for (; n; --n, ++w) {
            Bindings& bound = sets[key(w->dstSet)];
            if (w->descriptorType == VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER) bound.uniform = key(w->pBufferInfo->buffer);
            if (w->descriptorType == VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)
                bound.sampled[w->dstBinding] = viewImage.at(key(w->pImageInfo->imageView));
            if (w->descriptorType == VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                bound.storage[w->dstBinding] = viewImage.at(key(w->pImageInfo->imageView));
        }
    };
    vkd.CmdPipelineBarrier = [](VkCommandBuffer, VkPipelineStageFlags, VkPipelineStageFlags, VkDependencyFlags, uint32_t,
                                const VkMemoryBarrier*, uint32_t, const VkBufferMemoryBarrier*, uint32_t n,
                                const VkImageMemoryBarrier* b) {
        for (; n; --n, ++b) {
            const bool toRead = b->dstAccessMask & VK_ACCESS_SHADER_READ_BIT;
            const bool toWrite = b->dstAccessMask & VK_ACCESS_SHADER_WRITE_BIT;
            if ((b->srcAccessMask & VK_ACCESS_SHADER_WRITE_BIT) && toRead) unsynced.erase(key(b->image));
            if ((b->srcAccessMask & VK_ACCESS_SHADER_READ_BIT) && toWrite) pendingReads.erase(key(b->image));
        }
    };
    vkd.CmdCopyImage = [](VkCommandBuffer, VkImage, VkImageLayout, VkImage, VkImageLayout, uint32_t, const VkImageCopy*) {};
    vkd.CmdBindPipeline = [](VkCommandBuffer, VkPipelineBindPoint, VkPipeline p) { pipeline = key(p); };
    vkd.CmdBindDescriptorSets = [](VkCommandBuffer, VkPipelineBindPoint, VkPipelineLayout, uint32_t, uint32_t,
                                   const VkDescriptorSet* s, uint32_t, const uint32_t*) { set = key(*s); };
    vkd.CmdDispatch = [](VkCommandBuffer, uint32_t, uint32_t, uint32_t) {
        const Bindings& bound = sets.at(set);
        const uint32_t constants = bound.uniform ? memory.at(bufferMemory.at(bound.uniform))[3] : 0;
        const Step step{pipelineShader.at(pipeline), values(bound.sampled), values(bound.storage), constants};
        for (uint64_t image : step.in) assert(!unsynced.count(image));
        for (uint64_t image : step.out) assert(!pendingReads.count(image));
        pendingReads.insert(step.in.begin(), step.in.end());
        unsynced.insert(step.out.begin(), step.out.end());
        steps.push_back(step);
    };
    DESTROY(Buffer, VkBuffer);
    DESTROY(DescriptorPool, VkDescriptorPool);
    DESTROY(DescriptorSetLayout, VkDescriptorSetLayout);
    DESTROY(Image, VkImage);
    DESTROY(ImageView, VkImageView);
    DESTROY(Pipeline, VkPipeline);
    DESTROY(PipelineLayout, VkPipelineLayout);
    DESTROY(Sampler, VkSampler);
    DESTROY(ShaderModule, VkShaderModule);
    vkd.FreeMemory = [](VkDevice, VkDeviceMemory, const VkAllocationCallbacks*) {};
}

std::vector<Step> of(uint32_t shader) {
    std::vector<Step> found;
    for (const Step& step : steps)
        if (step.shader == shader) found.push_back(step);
    return found;
}

void check(LsfgChain& chain, uint64_t frame, size_t count, size_t generation) {
    const VkCommandBuffer cmd = (VkCommandBuffer)(uintptr_t)1;
    const VkImage target = (VkImage)(uintptr_t)0x100;
    steps.clear();
    chain.DispatchShared(cmd, frame);
    chain.DispatchGeneration(cmd, frame, count, generation, 0, target, {64, 32});

    const auto gamma = of(285), motion = of(289), detail = of(297), detailStart = of(281), motionNext = of(286);
    assert(gamma.size() == LSFG_MIP_LEVELS && motion.size() == LSFG_DELTA_INSTANCES);
    assert(detail.size() == LSFG_DELTA_INSTANCES && detailStart.size() == LSFG_DELTA_INSTANCES);

    std::set<uint64_t> written;
    for (const Step& step : steps) written.insert(step.out.begin(), step.out.end());

    for (size_t i = 0; i < LSFG_DELTA_INSTANCES; ++i) {
        Step motionStart{};
        for (const Step& step : of(280))
            if (step.out == motionNext[i].in) motionStart = step;
        assert(motionStart.in.size() == 5);

        const uint64_t gammaBefore = gamma[LSFG_FIRST_DELTA_LEVEL + i - 1].out[0];
        assert(detailStart[i].in[4] == gammaBefore);
        assert(detailStart[i].firstIterS == (i == 0));
        assert(detail[i].firstIterS == (i == 0));
        if (i == 0) {
            const uint64_t empty = motionStart.in[4];
            assert(!written.count(empty));
            assert(motion[i].in[2] == empty && detailStart[i].in[5] == empty && detail[i].in[1] == empty);
        } else {
            const uint64_t motionBefore = motion[i - 1].out[0];
            assert(motionStart.in[4] == motionBefore);
            assert(motion[i].in[2] == motionBefore);
            assert(detailStart[i].in[5] == motionBefore);
            assert(detail[i].in[1] == detail[i - 1].out[0]);
        }
    }
    const Step generate = steps.back();
    assert(generate.shader == 256);
    assert(generate.in[2] == gamma.back().out[0] && generate.in[3] == motion.back().out[0] &&
           generate.in[4] == detail.back().out[0]);
}

}

int main() {
    install();
    const Device device((VkDevice)(uintptr_t)1, (VkPhysicalDevice)(uintptr_t)1);
    const LsfgShaders shaders;
    LsfgChain chain(device, shaders, {256, 128}, LSFG_DEFAULT_FORMAT, 0.8f);
    assert(chain.Valid());
    const VkImageView view = (VkImageView)(uintptr_t)0x200;
    viewImage[key(view)] = 0x100;
    uint64_t frame = 0;
    for (size_t count = 1; count <= LSFG_MAX_GENERATIONS; ++count)
        for (size_t generation = 0; generation < count; ++generation) {
            chain.SetTarget(device, count, generation, 0, view);
            for (size_t history = 0; history < LSFG_HISTORY_SLOTS; ++history) check(chain, frame++, count, generation);
        }
}
