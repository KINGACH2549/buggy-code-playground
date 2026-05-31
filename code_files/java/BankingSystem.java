import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Simple banking system: accounts, transactions, transfers, and statements.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [Account.withdraw | ~line 76]:
 *   balance is decremented BEFORE validateWithdrawal() is called.
 *   The subclass checks `balance - amount < MIN_BALANCE` but balance is already
 *   reduced, so it re-subtracts `amount` from the already-reduced value —
 *   valid withdrawals are rejected and invalid ones can slip through.
 *   INTER-CONNECTED → InventoryManager.java BUG #1: Inventory.sell() has the
 *   same "modify-then-validate" pattern; both bugs must be fixed together to
 *   restore correct guard-before-mutate semantics across the system.
 *
 * BUG #2 [SavingsAccount.validateWithdrawal | ~line 96]:
 *   Because Bug #1 already decremented balance, this check now reads the
 *   POST-deduction balance and subtracts amount again. The effective guard is
 *   `(balance - amount) - amount < MIN_BALANCE`, which is two amounts short.
 */
public class BankingSystem {

    // -----------------------------------------------------------------------
    // Transaction
    // -----------------------------------------------------------------------

    public enum TransactionType { DEPOSIT, WITHDRAWAL, TRANSFER_IN, TRANSFER_OUT }

    public static class Transaction {
        private static final AtomicLong COUNTER = new AtomicLong(1);
        private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

        private final long id;
        private final TransactionType type;
        private final double amount;
        private final double balanceAfter;
        private final String description;
        private final LocalDateTime timestamp;

        public Transaction(TransactionType type, double amount, double balanceAfter, String description) {
            this.id = COUNTER.getAndIncrement();
            this.type = type;
            this.amount = amount;
            this.balanceAfter = balanceAfter;
            this.description = description;
            this.timestamp = LocalDateTime.now();
        }

        @Override
        public String toString() {
            return String.format("[%d] %s  %-18s  %+10.2f  balance: %10.2f  %s",
                    id, timestamp.format(FMT), type, amount, balanceAfter, description);
        }
    }

    // -----------------------------------------------------------------------
    // Account
    // -----------------------------------------------------------------------

    public static abstract class Account {
        private static final AtomicLong COUNTER = new AtomicLong(100_000);

        protected final long accountNumber;
        protected final String owner;
        protected double balance;
        protected final List<Transaction> transactions = new ArrayList<>();
        protected final LocalDateTime createdAt = LocalDateTime.now();

        public Account(String owner, double initialDeposit) {
            if (initialDeposit < 0) throw new IllegalArgumentException("Initial deposit cannot be negative");
            this.accountNumber = COUNTER.getAndIncrement();
            this.owner = owner;
            this.balance = initialDeposit;
            if (initialDeposit > 0) {
                transactions.add(new Transaction(TransactionType.DEPOSIT, initialDeposit, balance, "Account opened"));
            }
        }

        public void deposit(double amount) {
            if (amount <= 0) throw new IllegalArgumentException("Deposit amount must be positive");
            balance += amount;
            transactions.add(new Transaction(TransactionType.DEPOSIT, amount, balance, "Deposit"));
        }

        public void withdraw(double amount) {
            if (amount <= 0) throw new IllegalArgumentException("Withdrawal amount must be positive");
            balance -= amount; // BUG #1: balance decremented BEFORE validateWithdrawal(); subclass guard now checks already-reduced balance
            validateWithdrawal(amount);
            transactions.add(new Transaction(TransactionType.WITHDRAWAL, -amount, balance, "Withdrawal"));
        }

        protected abstract void validateWithdrawal(double amount);

        public double getBalance() { return balance; }
        public long getAccountNumber() { return accountNumber; }
        public String getOwner() { return owner; }
        public List<Transaction> getTransactions() { return Collections.unmodifiableList(transactions); }

        public void printStatement() {
            System.out.println("\n" + "=".repeat(80));
            System.out.printf("Account Statement | #%d | Owner: %s | Type: %s%n",
                    accountNumber, owner, getClass().getSimpleName());
            System.out.printf("Current Balance: %.2f%n", balance);
            System.out.println("-".repeat(80));
            transactions.forEach(System.out::println);
            System.out.println("=".repeat(80));
        }
    }

    public static class SavingsAccount extends Account {
        private static final double MIN_BALANCE = 100.0;
        private double interestRate;

        public SavingsAccount(String owner, double initialDeposit, double interestRate) {
            super(owner, initialDeposit);
            this.interestRate = interestRate;
        }

        @Override
        protected void validateWithdrawal(double amount) {
            if (balance - amount < MIN_BALANCE) {
                throw new IllegalStateException(
                        String.format("Insufficient funds. Minimum balance of %.2f must be maintained.", MIN_BALANCE));
            }
        }

        public void applyInterest() {
            double interest = balance * (interestRate / 100.0);
            balance += interest;
            transactions.add(new Transaction(TransactionType.DEPOSIT, interest, balance,
                    String.format("Interest applied (%.2f%%)", interestRate)));
        }
    }

    public static class CheckingAccount extends Account {
        private final double overdraftLimit;

        public CheckingAccount(String owner, double initialDeposit, double overdraftLimit) {
            super(owner, initialDeposit);
            this.overdraftLimit = overdraftLimit;
        }

        @Override
        protected void validateWithdrawal(double amount) {
            if (balance - amount < -overdraftLimit) {
                throw new IllegalStateException(
                        String.format("Exceeds overdraft limit of %.2f", overdraftLimit));
            }
        }
    }

    // -----------------------------------------------------------------------
    // Bank
    // -----------------------------------------------------------------------

    public static class Bank {
        private final String name;
        private final Map<Long, Account> accounts = new HashMap<>();

        public Bank(String name) {
            this.name = name;
        }

        public Account openSavings(String owner, double deposit, double interestRate) {
            SavingsAccount acct = new SavingsAccount(owner, deposit, interestRate);
            accounts.put(acct.getAccountNumber(), acct);
            System.out.printf("Opened savings account #%d for %s%n", acct.getAccountNumber(), owner);
            return acct;
        }

        public Account openChecking(String owner, double deposit, double overdraftLimit) {
            CheckingAccount acct = new CheckingAccount(owner, deposit, overdraftLimit);
            accounts.put(acct.getAccountNumber(), acct);
            System.out.printf("Opened checking account #%d for %s%n", acct.getAccountNumber(), owner);
            return acct;
        }

        public void transfer(long fromId, long toId, double amount) {
            Account from = getAccount(fromId);
            Account to = getAccount(toId);
            String desc = String.format("Transfer to #%d", toId);
            from.withdraw(amount);
            from.transactions.set(from.transactions.size() - 1,
                    new Transaction(TransactionType.TRANSFER_OUT, -amount, from.balance, desc));
            to.deposit(amount);
            to.transactions.set(to.transactions.size() - 1,
                    new Transaction(TransactionType.TRANSFER_IN, amount, to.balance,
                            String.format("Transfer from #%d", fromId)));
            System.out.printf("Transferred %.2f from #%d to #%d%n", amount, fromId, toId);
        }

        public Account getAccount(long id) {
            Account acct = accounts.get(id);
            if (acct == null) throw new NoSuchElementException("Account not found: " + id);
            return acct;
        }

        public void printSummary() {
            System.out.println("\n" + "=".repeat(50));
            System.out.printf("Bank: %s | Total accounts: %d%n", name, accounts.size());
            double totalDeposits = accounts.values().stream().mapToDouble(Account::getBalance).sum();
            System.out.printf("Total deposits held: %.2f%n", totalDeposits);
            System.out.println("=".repeat(50));
            accounts.values().forEach(a ->
                    System.out.printf("  #%-8d %-20s %-15s %10.2f%n",
                            a.getAccountNumber(), a.getOwner(),
                            a.getClass().getSimpleName(), a.getBalance()));
        }

        public List<Account> findByOwner(String owner) {
            return accounts.values().stream()
                    .filter(a -> a.getOwner().equalsIgnoreCase(owner))
                    .collect(Collectors.toList());
        }
    }

    // -----------------------------------------------------------------------
    // Main
    // -----------------------------------------------------------------------

    public static void main(String[] args) {
        Bank bank = new Bank("First National Bank");

        Account alice = bank.openSavings("Alice", 5000.0, 3.5);
        Account bob = bank.openChecking("Bob", 2000.0, 500.0);
        Account charlie = bank.openSavings("Charlie", 10000.0, 4.0);

        alice.deposit(1500.0);
        alice.withdraw(200.0);
        bank.transfer(alice.getAccountNumber(), bob.getAccountNumber(), 750.0);

        bob.withdraw(300.0);

        ((SavingsAccount) charlie).applyInterest();

        bank.printSummary();
        alice.printStatement();
        bob.printStatement();
    }
}
