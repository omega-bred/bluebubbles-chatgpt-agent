package io.breland.bbagent.server.ratelimit;

import static io.breland.bbagent.server.TimeSupport.offset;

import io.breland.bbagent.generated.model.AdminRateLimitUsage;
import io.breland.bbagent.generated.model.AdminRateLimitUsageResponse;
import io.breland.bbagent.generated.model.WebsiteUsageLimitSummary;
import io.breland.bbagent.server.admin.AccountBuckets;
import io.breland.bbagent.server.agent.IncomingMessage;
import io.breland.bbagent.server.agent.model_picker.ModelAccessService;
import io.breland.bbagent.server.agent.persistence.ratelimit.AppRateLimitUsageRepository.AccountUsage;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

@Service
public class MessageResponseRateLimitService {
  public static final String LIMIT_KEY = "message_responses_per_month";
  public static final String LIMIT_LABEL = "Monthly assistant responses";
  public static final String SCOPE_TYPE_ACCOUNT = "account";
  public static final long DEFAULT_PREMIUM_MONTHLY_LIMIT = 5_000L;
  public static final String DEFAULT_PREMIUM_MONTHLY_LIMIT_DISPLAY =
      NumberFormat.getIntegerInstance(Locale.US).format(DEFAULT_PREMIUM_MONTHLY_LIMIT);

  private final RateLimitService rateLimitService;
  private final ModelAccessService modelAccessService;
  private final long standardMonthlyLimit;
  private final long premiumMonthlyLimit;
  private final Clock clock;

  public MessageResponseRateLimitService(
      RateLimitService rateLimitService,
      ModelAccessService modelAccessService,
      @Value("${bbagent.rate-limit.message-responses.standard-monthly-limit:200}")
          long standardMonthlyLimit,
      @Value(
              "${bbagent.rate-limit.message-responses.premium-monthly-limit:"
                  + DEFAULT_PREMIUM_MONTHLY_LIMIT
                  + "}")
          long premiumMonthlyLimit,
      @Nullable Clock clock) {
    this.rateLimitService = rateLimitService;
    this.modelAccessService = modelAccessService;
    this.standardMonthlyLimit = standardMonthlyLimit;
    this.premiumMonthlyLimit = premiumMonthlyLimit;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  public MessageResponseLimitStatus statusFor(IncomingMessage message) {
    var access = modelAccessService.resolve(message);
    if (StringUtils.isBlank(access.accountId())) {
      return new MessageResponseLimitStatus(false, null, access.premium(), null);
    }
    return new MessageResponseLimitStatus(
        true, access.accountId(), access.premium(), rateLimitService.check(policyFor(access)));
  }

  public WebsiteUsageLimitSummary websiteUsageForAccountId(String accountId) {
    var policy = policyFor(modelAccessService.resolve(accountId));
    RateLimitStatus rateLimit =
        policy.scopeKey() == null ? policy.status(0L) : rateLimitService.check(policy);
    return new WebsiteUsageLimitSummary()
        .limitKey(rateLimit.limitKey())
        .limitLabel(rateLimit.limitLabel())
        .used(rateLimit.used())
        .limit(rateLimit.limit())
        .remaining(rateLimit.remaining())
        .percentage(rateLimit.percentage())
        .exhausted(rateLimit.exhausted())
        .windowStart(offset(rateLimit.windowStart()))
        .windowEnd(offset(rateLimit.windowEnd()));
  }

  public RateLimitDecision tryConsume(IncomingMessage message) {
    return tryConsume(modelAccessService.resolve(message));
  }

  public RateLimitDecision tryConsumeForAccountId(String accountId) {
    return tryConsume(modelAccessService.resolve(accountId));
  }

  private RateLimitDecision tryConsume(ModelAccessService.ModelAccess access) {
    var policy = policyFor(access);
    return policy.scopeKey() == null
        ? new RateLimitDecision(policy.status(0L), true, 1L)
        : rateLimitService.tryConsume(policy, 1L);
  }

  public AdminRateLimitUsageResponse adminUsage(@Nullable String limitKey, int maxRows) {
    Instant now = clock.instant();
    String requestedLimitKey = StringUtils.defaultIfBlank(limitKey, LIMIT_KEY);
    RateLimitWindow window = currentWindow();
    List<AdminRateLimitUsage> usages =
        LIMIT_KEY.equals(requestedLimitKey)
            ? rateLimitService
                .findAccountUsageForWindow(LIMIT_KEY, SCOPE_TYPE_ACCOUNT, window.start(), maxRows)
                .stream()
                .map(this::toAdminUsage)
                .toList()
            : List.of();
    return new AdminRateLimitUsageResponse()
        .generatedAt(offset(now))
        .limitKey(requestedLimitKey)
        .usages(usages);
  }

  private RateLimitPolicy policyFor(ModelAccessService.ModelAccess access) {
    return policyFor(
        StringUtils.defaultIfBlank(access.accountId(), null), access.premium(), currentWindow());
  }

  private RateLimitPolicy policyFor(String accountId, boolean premium, RateLimitWindow window) {
    return new RateLimitPolicy(
        LIMIT_KEY,
        LIMIT_LABEL,
        SCOPE_TYPE_ACCOUNT,
        accountId,
        premium ? premiumMonthlyLimit : standardMonthlyLimit,
        window.start(),
        window.end());
  }

  private AdminRateLimitUsage toAdminUsage(AccountUsage row) {
    var usage = row.getUsage();
    var window = new RateLimitWindow(usage.getWindowStart(), usage.getWindowEnd());
    var status = policyFor(usage.getScopeKey(), row.isPremium(), window).status(usage.getAmount());
    return new AdminRateLimitUsage()
        .limitKey(usage.getLimitKey())
        .limitLabel(LIMIT_LABEL)
        .scopeType(usage.getScopeType())
        .scopeKey(usage.getScopeKey())
        .accountId(usage.getScopeKey())
        .accountBucket(AccountBuckets.fromId(usage.getScopeKey()))
        .isPremium(row.isPremium())
        .used(status.used())
        .limit(status.limit())
        .remaining(status.remaining())
        .percentage(status.percentage())
        .exhausted(status.exhausted())
        .windowStart(offset(usage.getWindowStart()))
        .windowEnd(offset(usage.getWindowEnd()))
        .updatedAt(offset(usage.getUpdatedAt()));
  }

  private RateLimitWindow currentWindow() {
    YearMonth currentMonth = YearMonth.now(clock.withZone(ZoneOffset.UTC));
    Instant start = currentMonth.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    Instant end = currentMonth.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    return new RateLimitWindow(start, end);
  }

  public record MessageResponseLimitStatus(
      boolean tracked, String accountId, boolean premium, RateLimitStatus rateLimit) {}

  private record RateLimitWindow(Instant start, Instant end) {}
}
