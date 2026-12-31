#ifndef BLOCKBUDDY_CORE_H
#define BLOCKBUDDY_CORE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct BlockBuddyCoreHandle BlockBuddyCoreHandle;

BlockBuddyCoreHandle *bb_core_new(void);
void bb_core_free(BlockBuddyCoreHandle *handle);
void bb_string_free(char *s);

bool bb_is_adult_domain(const BlockBuddyCoreHandle *handle, const char *raw_domain);
bool bb_is_adult_url(const BlockBuddyCoreHandle *handle, const char *raw_url);
bool bb_is_adult_app(const BlockBuddyCoreHandle *handle, const char *bundle_or_name);
char *bb_extract_host(const char *raw_input);
bool bb_matches_domain_list(const char *host, const char *domains_newline_sep);

bool bb_is_schedule_active(
    bool enabled,
    int32_t start_minute_of_day,
    int32_t end_minute_of_day,
    uint8_t days_mask,
    uint8_t today_iso,
    int32_t current_minute
);

char *bb_muse_generate_secret(size_t num_bytes);
char *bb_muse_sign(
    const char *secret_hex,
    const char *target,
    int32_t duration_minutes,
    int64_t timestamp_sec,
    const char *nonce
);
int32_t bb_muse_verify(
    const BlockBuddyCoreHandle *handle,
    const char *secret_hex,
    const char *target,
    int32_t duration_minutes,
    int64_t timestamp_sec,
    const char *nonce,
    const char *signature_hex,
    int64_t now_epoch_sec
);

bool bb_muse_is_jailbreak(const char *text);
char *bb_muse_evaluate_socratic_json(
    const char *target,
    const char *user_messages_rs_sep,
    int32_t max_unlock_minutes
);
char *bb_muse_generate_challenge_code(void);
char *bb_muse_build_prompt(
    const char *target,
    const char *lock_context,
    const char *challenge_code,
    int32_t max_minutes
);
int32_t bb_muse_extract_verdict_minutes(
    const char *text,
    const char *expected_code,
    int32_t max_minutes
);

char *bb_hosts_merge(
    const BlockBuddyCoreHandle *handle,
    const char *existing_hosts,
    const char *extra_domains_newline_sep,
    bool include_safe_browsing
);

size_t bb_safe_browsing_domain_count(const BlockBuddyCoreHandle *handle);

#ifdef __cplusplus
}
#endif

#endif /* BLOCKBUDDY_CORE_H */
