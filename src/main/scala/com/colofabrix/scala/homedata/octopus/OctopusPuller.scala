package com.colofabrix.scala.homedata.octopus

import cats.effect.{ IO, Ref, Resource }
import cats.implicits.given
import com.colofabrix.scala.cuttlefish.*
import com.colofabrix.scala.cuttlefish.models.*
import com.colofabrix.scala.homedata.models.DataEntry
import com.colofabrix.scala.homedata.octopus.OctopusConfig.config.*
import com.colofabrix.scala.homedata.scrape.{ ScrapeLog, ScrapeService }
import com.colofabrix.scala.homedata.utils.fs2logging.*
import com.colofabrix.scala.timeflux.measures.*
import java.time.*
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*
import org.typelevel.log4cats.Logger
import org.typelevel.log4cats.slf4j.Slf4jLogger

final class OctopusPuller private (
  octopusClient: CuttlefishClient[IO],
  scrapeLog: ScrapeLog[IO],
  pagePacer: PagePacer,
) {

  private enum OctopusProduct(val value: String) {
    case Electricity extends OctopusProduct("electricity")
    case Gas         extends OctopusProduct("gas")
  }

  implicit private val logger: Logger[IO] =
    Slf4jLogger.getLogger[IO]

  def pullGasReadings(from: OffsetDateTime, to: OffsetDateTime): fs2.Stream[IO, DataEntry] =
    pullWithFilter(from, to, OctopusProduct.Gas)

  def pullElectricityReadings(from: OffsetDateTime, to: OffsetDateTime): fs2.Stream[IO, DataEntry] =
    pullWithFilter(from, to, OctopusProduct.Electricity)

  private def pullWithFilter(
    from: OffsetDateTime,
    to: OffsetDateTime,
    product: OctopusProduct,
  ): fs2.Stream[IO, DataEntry] =
    fs2.Stream.info(s"Pulling Octopus ${product.value} data from=$from to=$to") ++
    generatePullGaps(product, from, to)
      .debug { (gapFrom, gapTo) =>
        s"Pulling Octopus ${product.value} GAP data from=$gapFrom to=$gapTo"
      }
      .flatMap { (gapFrom, gapTo) =>
        octopusProductRequest(product, gapFrom, gapTo)
      }
      .onFinalize {
        logger.info(s"Completed pull of Octopus ${product.value}")
      }
      .map { reading =>
        val measure = reading.toMeasure
        DataEntry(measure, ScrapeService.Octopus, measure.time, product.value)
      }

  private def octopusProductRequest(
    product: OctopusProduct,
    from: OffsetDateTime,
    to: OffsetDateTime,
  ): fs2.Stream[IO, OctopusReading] =
    product match {
      case OctopusProduct.Gas =>
        val pageSize = Some(OctopusConfig.config.pageSize)

        val request =
          GasMeterConsumptionRequest(
            mprn = OctopusConfig.config.gasMprn,
            serial = OctopusConfig.config.gasSerial,
            fromDate = Some(from),
            toDate = Some(to),
            pageSize = pageSize,
            groupBy = None,
            orderBy = None,
            pageNumber = None,
          )

        OctopusPuller
          .pagedConsumption[GasMeterConsumptionRequest](
            request,
            (r, pageNumber) => PageNumber.refined[IO](pageNumber).map(page => r.copy(pageNumber = Some(page))),
            octopusClient.gasMeterConsumption,
            pagePacer,
          )
          .map {
            case MeterConsumption(consumption, intervalStart, _) =>
              OctopusReading.GasReading(intervalStart, consumption.value)
          }
      case OctopusProduct.Electricity =>
        val pageSize = Some(OctopusConfig.config.pageSize)

        val request =
          ElectricityMeterConsumptionRequest(
            mpan = OctopusConfig.config.electricityMpan,
            serial = OctopusConfig.config.electricitySerial,
            fromDate = Some(from),
            toDate = Some(to),
            pageSize = pageSize,
            groupBy = None,
            orderBy = None,
            pageNumber = None,
          )

        OctopusPuller
          .pagedConsumption[ElectricityMeterConsumptionRequest](
            request,
            (r, pageNumber) => PageNumber.refined[IO](pageNumber).map(page => r.copy(pageNumber = Some(page))),
            octopusClient.electricityMeterConsumption,
            pagePacer,
          )
          .map {
            case MeterConsumption(consumption, intervalStart, _) =>
              OctopusReading.ElectricityReading(intervalStart, consumption.value)
          }
    }

  private def generatePullGaps(
    product: OctopusProduct,
    from: OffsetDateTime,
    to: OffsetDateTime,
  ): fs2.Stream[IO, (OffsetDateTime, OffsetDateTime)] =
    fs2.Stream.emits {
      val missingSlots =
        Iterator.iterate(from)(_.plusMinutes(30))
          .takeWhile(_.isBefore(to))
          .toList
          .filterNot { slot =>
            scrapeLog.contains(ScrapeService.Octopus, slot, product.value)
          }

      groupContiguousSlots(missingSlots)
    }

  private def groupContiguousSlots(slots: List[OffsetDateTime]): List[(OffsetDateTime, OffsetDateTime)] =
    slots match {
      case Nil =>
        Nil
      case head :: tail =>
        tail
          .foldLeft(List((head, head))) {
            case (acc, slot) =>
              val (currentFrom, currentTo) = acc.head
              if slot == currentTo.plusMinutes(30) then
                (currentFrom, slot) :: acc.tail
              else
                (slot, slot) :: acc
          }
          .map { (gapFrom, gapTo) =>
            (gapFrom, gapTo.plusMinutes(30))
          }
          .reverse
    }

}

object OctopusPuller {

  implicit private val logger: Logger[IO] =
    Slf4jLogger.getLogger[IO]

  def apply(cuttlefishClient: CuttlefishClient[IO], scrapeLog: ScrapeLog[IO]): IO[OctopusPuller] =
    for
      _         <- logger.info(s"Initializing Octopus puller...")
      _         <- logger.debug(s"Octopus configuration: ${OctopusConfig.config}")
      _         <- cuttlefishClient.setApiKey(OctopusConfig.config.apiKey)
      pagePacer <- PagePacer.make(OctopusConfig.config.requestsPerSec)
      result     = new OctopusPuller(cuttlefishClient, scrapeLog, pagePacer)
      _         <- logger.info(s"Initialized Octopus puller")
    yield result

  private[octopus] def pagedConsumption[R](
    request: R,
    withPage: (R, Int) => IO[R],
    fetch: R => IO[PaginatedResponse[MeterConsumption]],
    pagePacer: PagePacer,
  ): fs2.Stream[IO, MeterConsumption] =
    def fetchPage(pageNumber: Int): IO[PaginatedResponse[MeterConsumption]] =
      withPage(request, pageNumber).flatMap { pageRequest =>
        pagePacer.acquire >> fetch(pageRequest)
      }

    fs2.Stream.eval(fetchPage(1)).flatMap { first =>
      val firstResults = fs2.Chunk.from(first.results)
      val totalCount   = first.count.value
      val pageSize     = first.results.size

      if totalCount <= pageSize || pageSize == 0 then
        fs2.Stream.chunk(firstResults)
      else
        val totalPages = Math.ceil(totalCount.toDouble / pageSize).toInt
        val remainingPages =
          fs2.Stream.range(2, totalPages + 1)
            .evalMap(fetchPage)
            .flatMap(r => fs2.Stream.emits(r.results))
        fs2.Stream.chunk(firstResults) ++ remainingPages
    }

}
