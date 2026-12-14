#include <linux/cpu.h>
#include <linux/init.h>
#include <linux/kernel.h>
#include <linux/kobject.h>
#include <linux/mm.h>
#include <linux/module.h>
#include <linux/sysfs.h>
#include <linux/sysinfo.h>

static struct kobject *gb_diagnostics_kobject;

static ssize_t online_cpus_show(struct kobject *object,
                                struct kobj_attribute *attribute,
                                char *buffer)
{
    (void)object;
    (void)attribute;
    return scnprintf(buffer, PAGE_SIZE, "%u\n", num_online_cpus());
}

static ssize_t total_memory_kb_show(struct kobject *object,
                                    struct kobj_attribute *attribute,
                                    char *buffer)
{
    struct sysinfo memory;

    (void)object;
    (void)attribute;
    si_meminfo(&memory);
    return scnprintf(buffer, PAGE_SIZE, "%llu\n",
                      (unsigned long long)memory.totalram *
                      memory.mem_unit / 1024ULL);
}

static struct kobj_attribute gb_online_cpus_attribute =
    __ATTR_RO(online_cpus);

static struct kobj_attribute gb_total_memory_kb_attribute =
    __ATTR_RO(total_memory_kb);

static struct attribute *gb_diagnostics_attributes[] = {
    &gb_online_cpus_attribute.attr,
    &gb_total_memory_kb_attribute.attr,
    NULL
};

static const struct attribute_group gb_diagnostics_group = {
    .attrs = gb_diagnostics_attributes
};

static int __init gb_ring0_boost_initialize(void)
{
    int status;

    gb_diagnostics_kobject =
        kobject_create_and_add("gb_ring0_boost", kernel_kobj);
    if (!gb_diagnostics_kobject)
        return -ENOMEM;

    status = sysfs_create_group(
        gb_diagnostics_kobject, &gb_diagnostics_group);
    if (status) {
        kobject_put(gb_diagnostics_kobject);
        gb_diagnostics_kobject = NULL;
        return status;
    }

    return 0;
}

static void __exit gb_ring0_boost_shutdown(void)
{
    if (!gb_diagnostics_kobject)
        return;

    sysfs_remove_group(
        gb_diagnostics_kobject, &gb_diagnostics_group);
    kobject_put(gb_diagnostics_kobject);
    gb_diagnostics_kobject = NULL;
}

module_init(gb_ring0_boost_initialize);
module_exit(gb_ring0_boost_shutdown);

MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("Gamebooster read-only kernel capability diagnostics");
