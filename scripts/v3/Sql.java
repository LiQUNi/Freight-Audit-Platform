import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/** V3-06 隔离演练最小 SQL 客户端：直接用 JDBC 连接隔离 PostgreSQL，输出竖线分隔行。 */
public class Sql {
    public static void main(String[] args) throws Exception {
        String url = args[0];
        String user = args[1];
        String password = args[2];
        String query = args[3];
        if (query.startsWith("@")) {
            query = java.nio.file.Files.readString(java.nio.file.Path.of(query.substring(1)));
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            boolean hasResult = statement.execute(query);
            if (!hasResult) {
                System.out.println("OK");
                return;
            }
            try (ResultSet rows = statement.getResultSet()) {
                int columns = rows.getMetaData().getColumnCount();
                while (rows.next()) {
                    StringBuilder line = new StringBuilder();
                    for (int index = 1; index <= columns; index++) {
                        if (index > 1) line.append('|');
                        String value = rows.getString(index);
                        line.append(value == null ? "" : value);
                    }
                    System.out.println(line);
                }
            }
        }
    }
}
