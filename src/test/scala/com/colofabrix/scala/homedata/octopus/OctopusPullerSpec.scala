package com.colofabrix.scala.homedata.octopus

import cats.effect.{ IO, Ref }
import cats.syntax.all.*
import com.colofabrix.scala.cuttlefish.models.*
import com.colofabrix.scala.homedata.tado.IOValues
import java.time.OffsetDateTime
import org.scalatest.freespec.AnyFreeSpecLike
import org.scalatest.matchers.should.Matchers

final class OctopusPullerSpec extends AnyFreeSpecLike with Matchers with IOValues {

  "OctopusPuller.pagedConsumption" - {

    "fetch every page" in {
      val pages =
        Map(
          1 -> Vector(1.0, 2.0),
          2 -> Vector(3.0, 4.0),
          3 -> Vector(5.0),
        )

      val (requested, values) =
        (for
          pacer     <- PagePacer.make(100000.0)
          ref       <- Ref.of[IO, List[Int]](Nil)
          fetch      = (page: Int) =>
                         ref.update(_ :+ page) >>
                         pageResponse(5, pages(page))
          readings  <- OctopusPuller.pagedConsumption[Int](0, (_, page) => IO.pure(page), fetch, pacer).compile.toVector
          requested <- ref.get
        yield
          (requested, readings.map(_.consumption.value))).result()

      requested shouldBe List(1, 2, 3)
      values shouldBe Vector(1.0, 2.0, 3.0, 4.0, 5.0)
    }

  }

  "PagePacer" - {

    "space request permits" in {
      val elapsedMillis =
        (for
          pacer <- PagePacer.make(20.0)
          start <- IO.monotonic
          _     <- List.fill(3)(()).traverse_(_ => pacer.acquire)
          end   <- IO.monotonic
        yield
          (end - start).toMillis).result()

      elapsedMillis should be >= 80L
    }

  }

  private def pageResponse(total: Int, values: Vector[Double]): IO[PaginatedResponse[MeterConsumption]] =
    Count.refined[IO](total).map { count =>
      val time = OffsetDateTime.parse("2026-12-21T09:00:00Z")
      val results =
        values.map { value =>
          MeterConsumption(Consumption(value), time, time.plusMinutes(30))
        }
      PaginatedResponse(count, None, None, results)
    }

}
