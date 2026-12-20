package pu.fmi.modelrent.homework.hw2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pu.fmi.modelrent.exception.ModelRentException;
import pu.fmi.modelrent.external.BillingService;
import pu.fmi.modelrent.external.NotificationService;
import pu.fmi.modelrent.external.PaymentDeclinedException;
import pu.fmi.modelrent.model.Client;
import pu.fmi.modelrent.model.Job;
import pu.fmi.modelrent.model.enums.JobStatus;
import pu.fmi.modelrent.model.enums.Role;
import pu.fmi.modelrent.repository.ModelRepository;
import pu.fmi.modelrent.service.JobService;
import pu.fmi.modelrent.service.PriceCalculator;

/**
 * Домашна работа 2: Поддръжката на ModelRent.
 *
 * <p>Всички тестове от домашното се пишат в този клас. Полетата, анотациите, {@code @BeforeEach} и
 * помощните методи ги добавяте вие. Пример за тест към тикет: {@link TicketExampleTest}.
 */
@ExtendWith(MockitoExtension.class)
class JobServiceTicketsTest {

  // банката и имейла са mock-ове, за да не чакаме и да не теглим истински пари
  @Mock private BillingService billingService;
  @Mock private NotificationService notificationService;

  private JobService jobService;

  @BeforeEach
  void setUp() {
    // repository и калкулатора са истински, те нямат нищо бавно в тях
    jobService = new JobService(
        new ModelRepository(),
        new PriceCalculator(),
        notificationService,
        billingService);
  }

  // помощен метод - пуска задача и я стартира, за да е RUNNING
  private Job createRunningJob(Client client, long tokens) {
    Job job = jobService.submitJob(client, "maritsa-small-1", tokens);
    jobService.startJob(job.getId());
    return job;
  }

  // ==================== Част 1. Тестът, на който никой не вярва ====================

  // 1а. Пуснах го - от 50 опита 5 паднаха с ModelRentException "Payment declined".
  //     Един опит който минава отнема около 3.5 сек, а един който пада около 1.5 сек.
  //     Бавен е, защото ползва истинските BillingService и NotificationService, а те
  //     спят 1.5 сек (банката) + 2 сек (имейла). Пада понякога, защото BillingService
  //     отказва плащането на случаен принцип (Random, около 1 от 10 пъти), т.е. резултата
  //     зависи от късмета, а не от нашия код.

  // 1б. Новият тест - с mock-ове е бърз и всеки път е еднакъв
  @Test
  void completeJobTest_withMocks() {
    Client ana = new Client("Ана", Role.STUDENT);
    Job job = createRunningJob(ana, 10_000);

    jobService.completeJob(job.getId());

    assertThat(job.getStatus()).isEqualTo(JobStatus.COMPLETED);
    assertThat(job.getModel().isBusy()).isFalse();
    assertThat(ana.getUsedTokensThisMonth()).isEqualTo(10_000);
    verify(billingService, times(1)).charge(ana, job.getPrice());
    verify(notificationService).send(ana, "Job #1 completed");
  }

  // ==================== Част 2. Пощенската кутия: основателно или не? ====================

  // Тикет #101: ОСНОВАТЕЛНО - след отказа на банката задачата наистина си остава RUNNING и моделът е зает, но токени не са добавени и имейл не е пратен.
  @Test
  void ticket101_cardDeclined() {
    // spy, за да мога да проверя дали addUsedTokens е викан
    Client ana = spy(new Client("Ана", Role.STUDENT));
    Job job = createRunningJob(ana, 10_000);

    doThrow(new PaymentDeclinedException("Card declined"))
        .when(billingService).charge(any(), any());

    assertThatThrownBy(() -> jobService.completeJob(job.getId()))
        .isInstanceOf(ModelRentException.class)
        .hasMessage("Payment declined");

    assertThat(job.getStatus()).isEqualTo(JobStatus.RUNNING);
    assertThat(job.getModel().isBusy()).isTrue();
    verify(ana, never()).addUsedTokens(anyLong());
    assertThat(ana.getUsedTokensThisMonth()).isEqualTo(0);
    verifyNoInteractions(notificationService);
  }

  // Тикет #102: НЕОСНОВАТЕЛНО - задачата наистина струва 0.00, но charge изобщо не е извикан, значи няма опит за плащане.
  @Test
  void ticket102_freeJobIsNotCharged() {
    Client maria = new Client("Мария", Role.PHD);
    Job job = createRunningJob(maria, 1);

    // 1 токен * 0.10 / 1000 = 0.0001, -30% = 0.00007 -> закръглено 0.00
    assertThat(job.getPrice()).isEqualByComparingTo("0.00");

    jobService.completeJob(job.getId());

    verify(billingService, never()).charge(any(), any());
    assertThat(job.getStatus()).isEqualTo(JobStatus.COMPLETED);
    verify(notificationService).send(maria, "Job #1 completed");
  }

  // Тикет #103: НЕОСНОВАТЕЛНО - имейлът наистина не е тръгнал, но задачата пак е приключена и е таксуван правилно с цената ѝ.
  @Test
  void ticket103_emailFailsButJobIsCompleted() {
    Client georgi = new Client("Георги", Role.PARTNER);
    Job job = createRunningJob(georgi, 10_000);

    // имейл сървъра "пада"
    doThrow(new RuntimeException("SMTP server is down"))
        .when(notificationService).send(any(), anyString());

    assertThatCode(() -> jobService.completeJob(job.getId()))
        .doesNotThrowAnyException();

    assertThat(job.getStatus()).isEqualTo(JobStatus.COMPLETED);
    assertThat(job.getModel().isBusy()).isFalse();
    assertThat(georgi.getUsedTokensThisMonth()).isEqualTo(10_000);
    // партньор няма отстъпка: 10 * 0.10 = 1.00
    assertThat(job.getPrice()).isEqualByComparingTo("1.00");
    verify(billingService, times(1)).charge(georgi, job.getPrice());
  }

  // Тикет #104: НЕОСНОВАТЕЛНО - първия път банката отказва и нищо не се записва, затова парите са взети само веднъж и токените са добавени само веднъж.
  @Test
  void ticket104_declinedThenSuccess() {
    Client ana = spy(new Client("Ана", Role.STUDENT));
    Job job = createRunningJob(ana, 10_000);

    // първия път отказва, втория път минава
    doThrow(new PaymentDeclinedException("Card declined"))
        .doNothing()
        .when(billingService).charge(any(), any());

    // първи опит
    assertThatThrownBy(() -> jobService.completeJob(job.getId()))
        .isInstanceOf(ModelRentException.class)
        .hasMessage("Payment declined");

    // между двата опита нищо не е променено
    assertThat(job.getStatus()).isEqualTo(JobStatus.RUNNING);
    assertThat(ana.getUsedTokensThisMonth()).isEqualTo(0);

    // втори опит
    jobService.completeJob(job.getId());

    assertThat(job.getStatus()).isEqualTo(JobStatus.COMPLETED);
    assertThat(ana.getUsedTokensThisMonth()).isEqualTo(10_000);
    // charge е викан 2 пъти, но първия път банката е отказала, значи реално е платено 1 път
    verify(billingService, times(2)).charge(ana, job.getPrice());
    verify(ana, times(1)).addUsedTokens(10_000);
    verify(notificationService, times(1)).send(ana, "Job #1 completed");
  }

  // Тикет #105: ОСНОВАТЕЛНО - задачата наистина е безплатна, но токените на Мария наистина са се увеличили с 1.
  @Test
  void ticket105_freeJobStillUsesQuota() {
    Client maria = new Client("Мария", Role.PHD);
    Job job = createRunningJob(maria, 1);

    jobService.completeJob(job.getId());

    assertThat(job.getPrice()).isEqualByComparingTo("0.00");
    assertThat(maria.getUsedTokensThisMonth()).isEqualTo(1);
  }
}
