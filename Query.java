package flightapp;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.sql.Types;
import java.sql.Connection;

/**
 * Runs queries against a back-end database
 */
public class Query extends QueryAbstract {
  //
  // Canned queries
  //

  // Example constant and instance variable that uses PreparedStatements.  You
  // DO NOT NEED to use this in your implementation; it's merely an example of
  // how to structure your constants, instance variables, initialization code,
  // utility functions, etc.
  private static final String FLIGHT_CAPACITY_SQL =
    "     SELECT a.num_seats"
    + "     FROM Flights f, N_Numbers n, Aircraft_Types a"
    + "    WHERE f.tail_num = n.n_number"
    + "      AND n.mfr_mdl_code = a.atid"
    + "      AND fid = ?";
  private PreparedStatement flightCapacityStmt;

  //
  // Instance variables
  //

  private String loggedInUsername = null;
  private List<int[]> lastSearchItineraries = new ArrayList<>();

  protected Query() throws SQLException, IOException {
    prepareStatements();
  }

  /**
   * Clear the data in any custom tables created.
   * 
   * WARNING! Do not drop any tables and do not clear the flights table.
   */
  public void clearTables() {
    try {
      // TODO: YOUR CODE HERE
      String[] myTables = {"Reservations_kstick22", "Users_kstick22"};
      for (String table : myTables) {
        try (Statement statement = conn.createStatement()) {
          statement.executeUpdate("DELETE FROM " + table);
        }
      }
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /*
   * prepare all the SQL statements in this method.
   */
  private void prepareStatements() throws SQLException {
    // Example initialization of a PreparedStatement. You DO NOT NEED to use
    // this in your implementation; it's merely an example of how to structure
    // your constants, instance variables, initialization code, utility
    // functions, etc.
    flightCapacityStmt = conn.prepareStatement(FLIGHT_CAPACITY_SQL);

    // TODO: YOUR CODE HERE
    conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
  }

  /* See QueryAbstract.java for javadoc */

  public String transaction_login(String username, String password) {
    if (loggedInUsername != null) {
      return "User already logged in\n";
    }
    String normalizedUsername = username.toLowerCase();
    try (PreparedStatement findUser = conn.prepareStatement("SELECT password FROM Users_kstick22 WHERE username = ?")) {
      findUser.setString(1, normalizedUsername);
      try (ResultSet userRow = findUser.executeQuery()) {
        if (!userRow.next()) {
          return "Login failed\n";
        }
        byte[] storedPassword = userRow.getBytes("password");
        if (!PasswordUtils.plaintextMatchesSaltedHash(password, storedPassword)) {
          return "Login failed\n";
        }
      }
      lastSearchItineraries = new ArrayList<>();
      loggedInUsername = normalizedUsername;
      return "Logged in as " + username + "\n";
    } catch (SQLException e) {
      return "Login failed\n";
    } 
  }

  /* See QueryAbstract.java for javadoc */
  public String transaction_createCustomer(String username, String password, int initAmount) {
    if (initAmount < 0) {
      return "Failed to create user\n";
    }
    String normalizedUsername = username.toLowerCase();
    byte[] saltedHashedPassword = PasswordUtils.saltAndHashPassword(password);
    while (true) {
      try {
        conn.setAutoCommit(false);
        try (PreparedStatement insertUser = conn.prepareStatement(
            "INSERT INTO Users_kstick22 (username, password, balance) VALUES (?, ?, ?)")) {
          insertUser.setString(1, normalizedUsername);
          insertUser.setBytes(2, saltedHashedPassword);
          insertUser.setInt(3, initAmount);
          insertUser.executeUpdate();
        }
        conn.commit();
        return "Created user " + username + "\n";
      } catch (SQLException e) {
        try {
          conn.rollback();
        } catch (SQLException rollbackError) {
          return "Failed to create user\n";
        }
        if (!isRetryable(e)) {
          return "Failed to create user\n";
        }
      }
    }
  }

  /* See QueryAbstract.java for javadoc */
  public String transaction_search(String originCity, String destinationCity, 
                                   boolean directFlight, int dayOfMonth,
                                   int numberOfItineraries) {
    StringBuffer sb = new StringBuffer();
    List<int[]> itinerarySortKeys = new ArrayList<>();
    List<String> itineraryFlightLines = new ArrayList<>();
    lastSearchItineraries = new ArrayList<>();
    try {
      String searchSQL =
        "     SELECT f.fid, f.day_of_month, f.cid, f.op_carrier_flight_num, f.origin_city, f.dest_city,"
        + "          f.duration_mins, a.num_seats, f.price "
        + "     FROM Flights f, N_Numbers n, Aircraft_Types a"
        + "    WHERE f.tail_num = n.n_number AND n.mfr_mdl_code = a.atid"
        + "      AND f.origin_city = ?"
        + "      AND f.dest_city = ?"
        + "      AND f.day_of_month = ?"
        + "      AND f.cancelled = 0"
        + " ORDER BY f.duration_mins ASC, f.fid ASC"
        + "    LIMIT ?";
      PreparedStatement searchStatement = conn.prepareStatement(searchSQL);
      searchStatement.setString(1, originCity);
      searchStatement.setString(2, destinationCity);
      searchStatement.setInt(3, dayOfMonth);
      searchStatement.setInt(4, numberOfItineraries);
      ResultSet oneHopResults = searchStatement.executeQuery();
      while (oneHopResults.next()) {
        int result_fid = oneHopResults.getInt("fid");
        int result_dayOfMonth = oneHopResults.getInt("day_of_month");
        String result_carrierId = oneHopResults.getString("cid");
        String result_flightNum = oneHopResults.getString("op_carrier_flight_num");
        String result_originCity = oneHopResults.getString("origin_city");
        String result_destCity = oneHopResults.getString("dest_city");
        int result_duration = oneHopResults.getInt("duration_mins");
        int result_capacity = oneHopResults.getInt("num_seats");
        int result_price = oneHopResults.getInt("price");
        itinerarySortKeys.add(new int[] {result_duration, result_fid, -1});
        itineraryFlightLines.add("    ID:" + result_fid + " Day:" + result_dayOfMonth
                  + " Carrier:" + result_carrierId + " CarrierNum:" + result_flightNum
                  + " Origin:'" + result_originCity + "' Dest:'" + result_destCity
                  + "' Duration:" + result_duration + " Capacity:" + result_capacity
                  + " Price:" + result_price + "\n");
      }
      oneHopResults.close();
      searchStatement.close();
      int slotsRemaining = numberOfItineraries - itinerarySortKeys.size();
      if (!directFlight && slotsRemaining > 0) {
        String twoHopSQL =
            "     SELECT f1.fid AS fid1, f1.day_of_month AS day1, f1.cid AS cid1,"
          + "          f1.op_carrier_flight_num AS num1, f1.origin_city AS origin1,"
          + "          f1.dest_city AS dest1, f1.duration_mins AS duration1,"
          + "          a1.num_seats AS capacity1, f1.price AS price1,"
          + "          f2.fid AS fid2, f2.day_of_month AS day2, f2.cid AS cid2,"
          + "          f2.op_carrier_flight_num AS num2, f2.origin_city AS origin2,"
          + "          f2.dest_city AS dest2, f2.duration_mins AS duration2,"
          + "          a2.num_seats AS capacity2, f2.price AS price2 "
          + "     FROM Flights f1, Flights f2, N_Numbers n1, N_Numbers n2,"
          + "          Aircraft_Types a1, Aircraft_Types a2"
          + "    WHERE f1.tail_num = n1.n_number AND n1.mfr_mdl_code = a1.atid"
          + "      AND f2.tail_num = n2.n_number AND n2.mfr_mdl_code = a2.atid"
          + "      AND f1.dest_city = f2.origin_city"
          + "      AND f1.year = f2.year AND f1.month = f2.month"
          + "      AND f1.day_of_month = f2.day_of_month"
          + "      AND f1.origin_city = ?"
          + "      AND f2.dest_city = ?"
          + "      AND f1.day_of_month = ?"
          + "      AND f1.cancelled = 0 AND f2.cancelled = 0"
          + " ORDER BY (f1.duration_mins + f2.duration_mins) ASC, f1.fid ASC, f2.fid ASC"
          + "    LIMIT ?";
        PreparedStatement twoHopStatement = conn.prepareStatement(twoHopSQL);
        twoHopStatement.setString(1, originCity);
        twoHopStatement.setString(2, destinationCity);
        twoHopStatement.setInt(3, dayOfMonth);
        twoHopStatement.setInt(4, slotsRemaining);
        ResultSet twoHopResults = twoHopStatement.executeQuery();
        while (twoHopResults.next()) {
          int result_fid1 = twoHopResults.getInt("fid1");
          int result_duration1 = twoHopResults.getInt("duration1");
          int result_fid2 = twoHopResults.getInt("fid2");
          int result_duration2 = twoHopResults.getInt("duration2");
          itinerarySortKeys.add(new int[] {result_duration1 + result_duration2,
                                           result_fid1, result_fid2});
          itineraryFlightLines.add(
                    "    ID:" + result_fid1 + " Day:" + twoHopResults.getInt("day1")
                  + " Carrier:" + twoHopResults.getString("cid1")
                  + " CarrierNum:" + twoHopResults.getString("num1")
                  + " Origin:'" + twoHopResults.getString("origin1")
                  + "' Dest:'" + twoHopResults.getString("dest1")
                  + "' Duration:" + result_duration1
                  + " Capacity:" + twoHopResults.getInt("capacity1")
                  + " Price:" + twoHopResults.getInt("price1") + "\n"
                  + "    ID:" + result_fid2 
                  + " Day:" + twoHopResults.getInt("day2")
                  + " Carrier:" + twoHopResults.getString("cid2")
                  + " CarrierNum:" + twoHopResults.getString("num2")
                  + " Origin:'" + twoHopResults.getString("origin2")
                  + "' Dest:'" + twoHopResults.getString("dest2")
                  + "' Duration:" + result_duration2
                  + " Capacity:" + twoHopResults.getInt("capacity2")
                  + " Price:" + twoHopResults.getInt("price2") + "\n");
        }
        twoHopResults.close();
        twoHopStatement.close();
      }
      if (itinerarySortKeys.isEmpty()) {
        return "No flights match your selection\n";
      }
      List<Integer> sortedOrder = new ArrayList<>();
      for (int position = 0; position < itinerarySortKeys.size(); position++) {
        sortedOrder.add(position);
      }
      sortedOrder.sort((positionA, positionB) -> {
        int[] keyA = itinerarySortKeys.get(positionA);
        int[] keyB = itinerarySortKeys.get(positionB);
        for (int field = 0; field < keyA.length; field++) {
          if (keyA[field] != keyB[field]) {
            return Integer.compare(keyA[field], keyB[field]);
          }
        }
        return 0;
      });
      for (int itineraryNumber = 0; itineraryNumber < sortedOrder.size(); itineraryNumber++) {
        int originalPosition = sortedOrder.get(itineraryNumber);
        int[] sortKey = itinerarySortKeys.get(originalPosition);
        int flightCount = (sortKey[2] == -1) ? 1 : 2;
        sb.append("Itinerary " + itineraryNumber + ": " + flightCount + " flight(s), "
                  + sortKey[0] + " minutes\n");
        sb.append(itineraryFlightLines.get(originalPosition));
        lastSearchItineraries.add(new int[] {sortKey[1], sortKey[2], dayOfMonth});
      }
    } catch (SQLException e) {
      e.printStackTrace();
      return "Failed to search\n";
    }
    return sb.toString();
  }

  public String transaction_book(int itineraryId) {
    // TODO: YOUR CODE HERE
    if (loggedInUsername == null) {
      return "Cannot book reservations, not logged in\n";
    }
    if (itineraryId < 0 || itineraryId >= lastSearchItineraries.size()) {
      return "No such itinerary " + itineraryId + "\n";
    }
    int[] chosenItinerary = lastSearchItineraries.get(itineraryId);
    int firstFid = chosenItinerary[0];
    int secondFid = chosenItinerary[1];
    int dayOfMonth = chosenItinerary[2];
    int[] fidsToBook = (secondFid == -1) ? new int[] {firstFid} : new int[] {firstFid, secondFid};
    while (true) {
      try {
        conn.setAutoCommit(false);
        String sameDaySQL =
            "SELECT COUNT(*) FROM Reservations_kstick22 r, Flights f "
            + "WHERE r.username = ? AND r.fid1 = f.fid AND f.day_of_month = ?";
        try (PreparedStatement sameDayStatement = conn.prepareStatement(sameDaySQL)) {
          sameDayStatement.setString(1, loggedInUsername);
          sameDayStatement.setInt(2, dayOfMonth);
          try (ResultSet sameDayResult = sameDayStatement.executeQuery()) {
            sameDayResult.next();
            if (sameDayResult.getInt(1) > 0) {
              conn.rollback();
              return "You cannot book two flights in the same day\n";
            }
          }
        }
        String bookedSeatsSQL =
            "SELECT COUNT(*) FROM Reservations_kstick22 WHERE fid1 = ? OR fid2 = ?";
        try (PreparedStatement bookedSeatsStatement = conn.prepareStatement(bookedSeatsSQL)) {
          for (int fid : fidsToBook) {
            bookedSeatsStatement.setInt(1, fid);
            bookedSeatsStatement.setInt(2, fid);
            try (ResultSet bookedSeatsResult = bookedSeatsStatement.executeQuery()) {
              bookedSeatsResult.next();
              if (bookedSeatsResult.getInt(1) >= getFlightCapacity(fid)) {
                conn.rollback();
                return "Booking failed\n";
              }
            }
          }
        }
        int newReservationId;
        try (PreparedStatement nextIdStatement = conn.prepareStatement(
                 "SELECT COALESCE(MAX(rid), 0) + 1 FROM Reservations_kstick22");
             ResultSet nextIdResult = nextIdStatement.executeQuery()) {
          nextIdResult.next();
          newReservationId = nextIdResult.getInt(1);
        }
        String insertSQL =
            "INSERT INTO Reservations_kstick22 (rid, username, fid1, fid2, paid, canceled) "
            + "VALUES (?, ?, ?, ?, 0, 0)";
        try (PreparedStatement insertStatement = conn.prepareStatement(insertSQL)) {
          insertStatement.setInt(1, newReservationId);
          insertStatement.setString(2, loggedInUsername);
          insertStatement.setInt(3, firstFid);
          if (secondFid == -1) {
            insertStatement.setNull(4, Types.INTEGER);
          } else {
            insertStatement.setInt(4, secondFid);
          }
          insertStatement.executeUpdate();
        }
        conn.commit();
        return "Booked flight(s), reservation ID: " + newReservationId + "\n";
      } catch (SQLException e) {
        try {
          conn.rollback();
        } catch (SQLException rollbackError) {
          return "Booking failed\n";
        }
        if (!isRetryable(e)) {
          return "Booking failed\n";
        }
      }
    }
  }

  /* See QueryAbstract.java for javadoc */
  public String transaction_pay(int reservationId) {
    // TODO: YOUR CODE HERE
    if (loggedInUsername == null) {
      return "Cannot pay, not logged in\n";
    }
    while (true) {
      try {
        conn.setAutoCommit(false);
        String unpaidReservationSQL =
            "SELECT f1.price + COALESCE(f2.price, 0) AS cost "
            + "FROM Reservations_kstick22 r "
            + "JOIN Flights f1 ON r.fid1 = f1.fid "
            + "LEFT JOIN Flights f2 ON r.fid2 = f2.fid "
            + "WHERE r.rid = ? AND r.username = ? AND r.paid = 0";
        int cost;
        try (PreparedStatement reservationStatement = conn.prepareStatement(unpaidReservationSQL)) {
          reservationStatement.setInt(1, reservationId);
          reservationStatement.setString(2, loggedInUsername);
          try (ResultSet reservationResult = reservationStatement.executeQuery()) {
            if (!reservationResult.next()) {
              conn.rollback();
              return "Cannot find unpaid reservation " + reservationId
                  + " under user: " + loggedInUsername + "\n";
            }
            cost = reservationResult.getInt("cost");
          }
        }
        int balance;
        try (PreparedStatement balanceStatement = conn.prepareStatement(
            "SELECT balance FROM Users_kstick22 WHERE username = ?")) {
          balanceStatement.setString(1, loggedInUsername);
          try (ResultSet balanceResult = balanceStatement.executeQuery()) {
            balanceResult.next();
            balance = balanceResult.getInt("balance");
          }
        }
        if (balance < cost) {
          conn.rollback();
          return "User has only " + balance + " in account but itinerary costs " + cost + "\n";
        }
        try (PreparedStatement chargeStatement = conn.prepareStatement(
            "UPDATE Users_kstick22 SET balance = balance - ? WHERE username = ?")) {
          chargeStatement.setInt(1, cost);
          chargeStatement.setString(2, loggedInUsername);
          chargeStatement.executeUpdate();
        }
        try (PreparedStatement markPaidStatement = conn.prepareStatement(
            "UPDATE Reservations_kstick22 SET paid = 1 WHERE rid = ?")) {
          markPaidStatement.setInt(1, reservationId);
          markPaidStatement.executeUpdate();
        }
        conn.commit();
        return "Paid reservation: " + reservationId + " remaining balance: " + (balance - cost) + "\n";
      } catch (SQLException e) {
        try {
          conn.rollback();
        } catch (SQLException rollbackError) {
          return "Failed to pay for reservation " + reservationId + "\n";
        }
        if (!isRetryable(e)) {
          return "Failed to pay for reservation " + reservationId + "\n";
        }
      }
    }
  }

  /* See QueryAbstract.java for javadoc */
  public String transaction_reservations() {
    // TODO: YOUR CODE HERE
    if (loggedInUsername == null) {
      return "Cannot view reservations, not logged in\n";
    }
    try {
      String reservationsSQL =
          "SELECT r.rid, r.paid, "
          + "     f1.fid AS fid1, f1.day_of_month AS day1, f1.cid AS cid1, "
          + "     f1.op_carrier_flight_num AS num1, f1.origin_city AS origin1, "
          + "     f1.dest_city AS dest1, f1.duration_mins AS duration1, "
          + "     a1.num_seats AS capacity1, f1.price AS price1, "
          + "     f2.fid AS fid2, f2.day_of_month AS day2, f2.cid AS cid2, "
          + "     f2.op_carrier_flight_num AS num2, f2.origin_city AS origin2, "
          + "     f2.dest_city AS dest2, f2.duration_mins AS duration2, "
          + "     a2.num_seats AS capacity2, f2.price AS price2 "
          + "FROM Reservations_kstick22 r "
          + "JOIN Flights f1 ON r.fid1 = f1.fid "
          + "JOIN N_Numbers n1 ON f1.tail_num = n1.n_number "
          + "JOIN Aircraft_Types a1 ON n1.mfr_mdl_code = a1.atid "
          + "LEFT JOIN Flights f2 ON r.fid2 = f2.fid "
          + "LEFT JOIN N_Numbers n2 ON f2.tail_num = n2.n_number "
          + "LEFT JOIN Aircraft_Types a2 ON n2.mfr_mdl_code = a2.atid "
          + "WHERE r.username = ? "
          + "ORDER BY r.rid";
      StringBuilder output = new StringBuilder();
      try (PreparedStatement reservationsStatement = conn.prepareStatement(reservationsSQL)) {
        reservationsStatement.setString(1, loggedInUsername);
        try (ResultSet reservationRows = reservationsStatement.executeQuery()) {
          while (reservationRows.next()) {
            String paidStatus = (reservationRows.getInt("paid") == 1) ? "paid" : "unpaid";
            output.append("Reservation " + reservationRows.getInt("rid")
                          + " (" + paidStatus + "):\n");
            Flight firstFlight = new Flight(
                reservationRows.getInt("fid1"),
                reservationRows.getInt("day1"), 
                reservationRows.getString("cid1"),
                reservationRows.getString("num1"), 
                reservationRows.getString("origin1"),
                reservationRows.getString("dest1"), 
                reservationRows.getInt("duration1"),
                reservationRows.getInt("capacity1"), 
                reservationRows.getInt("price1"));
            output.append(firstFlight + "\n");
            int secondFid = reservationRows.getInt("fid2");
            if (!reservationRows.wasNull()) {
              Flight secondFlight = new Flight(
                  secondFid,
                  reservationRows.getInt("day2"), 
                  reservationRows.getString("cid2"),
                  reservationRows.getString("num2"), 
                  reservationRows.getString("origin2"),
                  reservationRows.getString("dest2"), 
                  reservationRows.getInt("duration2"),
                  reservationRows.getInt("capacity2"), 
                  reservationRows.getInt("price2"));
              output.append(secondFlight + "\n");
            }
          }
        }
      }
      if (output.length() == 0) {
        return "No reservations found\n";
      }
      return output.toString();
    } catch (SQLException e) {
      return "Failed to retrieve reservations\n";
    }
  }

  /**
   * Example utility function that uses PreparedStatements.  You DO NOT NEED
   * to use this in your implementation; it's merely an example of how to
   * structure your constants, instance variables, initialization code,
   * utility functions, etc.
   */
  private int getFlightCapacity(int fid) throws SQLException {
    flightCapacityStmt.clearParameters();
    flightCapacityStmt.setInt(1, fid);

    ResultSet results = flightCapacityStmt.executeQuery();
    results.next();
    int capacity = results.getInt("num_seats");
    results.close();

    return capacity;
  }

  /**
   * Utility function to determine whether an error was caused by a retryable
   * error, such as a deadlock.
   */
  private static boolean isRetryable(SQLException e) {
    return "40001".equals(e.getSQLState()) || "40P01".equals(e.getSQLState());
  }

  /**
   * A class to store information about a single flight
   */
  class Flight {
    public int fid;
    public int dayOfMonth;
    public String carrierId;
    public String carrierNum;
    public String originCity;
    public String destCity;
    public int duration;
    public int capacity;
    public int price;

    Flight(int id, int day, String carrier, String cnum, String origin, String dest, int dur,
           int cap, int pri) {
      fid = id;
      dayOfMonth = day;
      carrierId = carrier;
      carrierNum = cnum;
      originCity = origin;
      destCity = dest;
      duration = dur;
      capacity = cap;
      price = pri;
    }
    
    @Override
    public String toString() {
      return "    ID:" + fid + " Day:" + dayOfMonth + " Carrier:" + carrierId
          + " CarrierNum:" + carrierNum + " Origin:'" + originCity + "' Dest:'" + destCity
          + "' Duration:" + duration + " Capacity:" + capacity + " Price:" + price;
    }
  }
}
