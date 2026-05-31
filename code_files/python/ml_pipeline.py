"""
A from-scratch ML pipeline: preprocessing, feature engineering,
Naive Bayes classifier, evaluation, and cross-validation.
No third-party libraries required.

=== KNOWN BUGS (for AI debugging practice) ===
BUG #1 [StandardScaler.fit | line ~37]:
    Variance is divided by (len(vals) - 1) instead of len(vals). This uses the
    sample-variance formula (Bessel's correction) which is mathematically wrong
    for a population scaler and crashes with ZeroDivisionError when a column has
    only one unique value.
    INTER-CONNECTED → data_structures.py BUG #1: MinHeap returns elements in
    descending order, so any pipeline step relying on priority ordering feeds
    incorrectly scaled features into the wrong slots.

BUG #2 [cross_validate | line ~257]:
    The training set slice uses `shuffled[: (i + 1) * fold_size]` as the left
    portion, which INCLUDES the validation fold in training — classic data leakage.
    Reported CV scores will be artificially inflated.
"""

import math
import random
import csv
import json
from collections import defaultdict, Counter
from dataclasses import dataclass, field
from typing import Any, Callable


# ---------------------------------------------------------------------------
# Data types
# ---------------------------------------------------------------------------

Row = dict[str, Any]
Dataset = list[Row]


# ---------------------------------------------------------------------------
# Preprocessing
# ---------------------------------------------------------------------------

class StandardScaler:
    def __init__(self) -> None:
        self._means: dict[str, float] = {}
        self._stds: dict[str, float] = {}

    def fit(self, data: Dataset, columns: list[str]) -> "StandardScaler":
        for col in columns:
            vals = [float(row[col]) for row in data if row.get(col) is not None]
            mean = sum(vals) / len(vals)
            variance = sum((v - mean) ** 2 for v in vals) / (len(vals) - 1)  # BUG #1: should divide by len(vals); (len-1) crashes when n=1 and inflates std for small groups
            self._means[col] = mean
            self._stds[col] = math.sqrt(variance) or 1.0
        return self

    def transform(self, data: Dataset, columns: list[str]) -> Dataset:
        result = []
        for row in data:
            new_row = dict(row)
            for col in columns:
                if col in new_row and new_row[col] is not None:
                    new_row[col] = (float(new_row[col]) - self._means[col]) / self._stds[col]
            result.append(new_row)
        return result

    def fit_transform(self, data: Dataset, columns: list[str]) -> Dataset:
        return self.fit(data, columns).transform(data, columns)


class LabelEncoder:
    def __init__(self) -> None:
        self._mapping: dict[str, dict[Any, int]] = {}
        self._inverse: dict[str, dict[int, Any]] = {}

    def fit(self, data: Dataset, columns: list[str]) -> "LabelEncoder":
        for col in columns:
            unique = sorted({row[col] for row in data if row.get(col) is not None})
            self._mapping[col] = {v: i for i, v in enumerate(unique)}
            self._inverse[col] = {i: v for v, i in self._mapping[col].items()}
        return self

    def transform(self, data: Dataset, columns: list[str]) -> Dataset:
        result = []
        for row in data:
            new_row = dict(row)
            for col in columns:
                if col in new_row:
                    new_row[col] = self._mapping[col].get(new_row[col], -1)
            result.append(new_row)
        return result

    def inverse_transform(self, col: str, val: int) -> Any:
        return self._inverse.get(col, {}).get(val, None)


class MissingValueImputer:
    def __init__(self, strategy: str = "mean") -> None:
        assert strategy in ("mean", "median", "mode", "constant")
        self.strategy = strategy
        self._fill_values: dict[str, Any] = {}

    def fit(self, data: Dataset, columns: list[str], constant: Any = 0) -> "MissingValueImputer":
        for col in columns:
            vals = [row[col] for row in data if row.get(col) is not None]
            if self.strategy == "mean":
                self._fill_values[col] = sum(float(v) for v in vals) / len(vals)
            elif self.strategy == "median":
                s = sorted(float(v) for v in vals)
                mid = len(s) // 2
                self._fill_values[col] = s[mid] if len(s) % 2 else (s[mid - 1] + s[mid]) / 2
            elif self.strategy == "mode":
                self._fill_values[col] = Counter(vals).most_common(1)[0][0]
            else:
                self._fill_values[col] = constant
        return self

    def transform(self, data: Dataset, columns: list[str]) -> Dataset:
        result = []
        for row in data:
            new_row = dict(row)
            for col in columns:
                if new_row.get(col) is None:
                    new_row[col] = self._fill_values.get(col)
            result.append(new_row)
        return result


# ---------------------------------------------------------------------------
# Feature engineering
# ---------------------------------------------------------------------------

class PolynomialFeatures:
    def __init__(self, degree: int = 2, columns: list[str] | None = None) -> None:
        self.degree = degree
        self.columns = columns or []

    def transform(self, data: Dataset) -> Dataset:
        result = []
        for row in data:
            new_row = dict(row)
            for col in self.columns:
                for d in range(2, self.degree + 1):
                    new_row[f"{col}^{d}"] = float(row[col]) ** d
            result.append(new_row)
        return result


# ---------------------------------------------------------------------------
# Naive Bayes Classifier
# ---------------------------------------------------------------------------

class GaussianNaiveBayes:
    def __init__(self) -> None:
        self._class_priors: dict[Any, float] = {}
        self._means: dict[Any, dict[str, float]] = {}
        self._variances: dict[Any, dict[str, float]] = {}
        self._feature_cols: list[str] = []

    def fit(self, data: Dataset, feature_cols: list[str], label_col: str) -> "GaussianNaiveBayes":
        self._feature_cols = feature_cols
        total = len(data)
        classes = defaultdict(list)
        for row in data:
            classes[row[label_col]].append(row)

        for cls, rows in classes.items():
            self._class_priors[cls] = len(rows) / total
            self._means[cls] = {}
            self._variances[cls] = {}
            for col in feature_cols:
                vals = [float(r[col]) for r in rows]
                mean = sum(vals) / len(vals)
                var = sum((v - mean) ** 2 for v in vals) / len(vals) + 1e-9
                self._means[cls][col] = mean
                self._variances[cls][col] = var
        return self

    def _log_likelihood(self, cls: Any, row: Row) -> float:
        log_prob = math.log(self._class_priors[cls])
        for col in self._feature_cols:
            mean = self._means[cls][col]
            var = self._variances[cls][col]
            x = float(row[col])
            log_prob += -0.5 * math.log(2 * math.pi * var)
            log_prob += -((x - mean) ** 2) / (2 * var)
        return log_prob

    def predict(self, row: Row) -> Any:
        return max(self._class_priors, key=lambda cls: self._log_likelihood(cls, row))

    def predict_proba(self, row: Row) -> dict[Any, float]:
        log_probs = {cls: self._log_likelihood(cls, row) for cls in self._class_priors}
        max_log = max(log_probs.values())
        probs = {cls: math.exp(lp - max_log) for cls, lp in log_probs.items()}
        total = sum(probs.values())
        return {cls: p / total for cls, p in probs.items()}


# ---------------------------------------------------------------------------
# Evaluation
# ---------------------------------------------------------------------------

@dataclass
class ClassificationReport:
    accuracy: float
    precision: dict[Any, float] = field(default_factory=dict)
    recall: dict[Any, float] = field(default_factory=dict)
    f1: dict[Any, float] = field(default_factory=dict)
    confusion_matrix: dict[Any, dict[Any, int]] = field(default_factory=dict)

    def __str__(self) -> str:
        lines = [f"Accuracy: {self.accuracy:.4f}", ""]
        classes = sorted(self.precision.keys())
        lines.append(f"{'Class':<12} {'Precision':>10} {'Recall':>10} {'F1':>10}")
        lines.append("-" * 44)
        for cls in classes:
            lines.append(
                f"{str(cls):<12} {self.precision[cls]:>10.4f} "
                f"{self.recall[cls]:>10.4f} {self.f1[cls]:>10.4f}"
            )
        return "\n".join(lines)


def evaluate(
    model: GaussianNaiveBayes,
    data: Dataset,
    feature_cols: list[str],
    label_col: str,
) -> ClassificationReport:
    y_true = [row[label_col] for row in data]
    y_pred = [model.predict(row) for row in data]
    classes = list(set(y_true) | set(y_pred))

    cm: dict[Any, dict[Any, int]] = {c: {c2: 0 for c2 in classes} for c in classes}
    for t, p in zip(y_true, y_pred):
        cm[t][p] += 1

    accuracy = sum(t == p for t, p in zip(y_true, y_pred)) / len(y_true)
    precision, recall, f1 = {}, {}, {}
    for cls in classes:
        tp = cm[cls][cls]
        fp = sum(cm[c][cls] for c in classes if c != cls)
        fn = sum(cm[cls][c] for c in classes if c != cls)
        precision[cls] = tp / (tp + fp) if tp + fp else 0.0
        recall[cls] = tp / (tp + fn) if tp + fn else 0.0
        denom = precision[cls] + recall[cls]
        f1[cls] = 2 * precision[cls] * recall[cls] / denom if denom else 0.0

    return ClassificationReport(
        accuracy=accuracy,
        precision=precision,
        recall=recall,
        f1=f1,
        confusion_matrix=cm,
    )


def cross_validate(
    data: Dataset,
    feature_cols: list[str],
    label_col: str,
    k: int = 5,
    seed: int = 42,
) -> list[float]:
    rng = random.Random(seed)
    shuffled = data[:]
    rng.shuffle(shuffled)
    fold_size = len(shuffled) // k
    scores = []
    for i in range(k):
        val = shuffled[i * fold_size: (i + 1) * fold_size]
        train = shuffled[: (i + 1) * fold_size] + shuffled[(i + 1) * fold_size:]  # BUG #2: left slice should end at i*fold_size; this includes the validation fold in training (data leakage)
        model = GaussianNaiveBayes().fit(train, feature_cols, label_col)
        report = evaluate(model, val, feature_cols, label_col)
        scores.append(report.accuracy)
    return scores


# ---------------------------------------------------------------------------
# Pipeline
# ---------------------------------------------------------------------------

class Pipeline:
    def __init__(self, steps: list[tuple[str, Any]]) -> None:
        self.steps = steps

    def fit_transform(self, data: Dataset) -> Dataset:
        for name, step in self.steps:
            if hasattr(step, "fit_transform"):
                data = step.fit_transform(data)
            elif hasattr(step, "transform"):
                data = step.transform(data)
        return data


# ---------------------------------------------------------------------------
# Demo
# ---------------------------------------------------------------------------

if __name__ == "__main__":
    random.seed(0)

    def make_dataset(n: int) -> Dataset:
        data = []
        for _ in range(n):
            label = random.choice(["cat", "dog"])
            data.append({
                "weight": random.gauss(4.0 if label == "cat" else 25.0, 1.5),
                "height": random.gauss(25.0 if label == "cat" else 55.0, 5.0),
                "speed": random.gauss(12.0 if label == "cat" else 20.0, 3.0),
                "label": label,
            })
        return data

    dataset = make_dataset(500)
    feature_cols = ["weight", "height", "speed"]

    split = int(0.8 * len(dataset))
    train_data, test_data = dataset[:split], dataset[split:]

    scaler = StandardScaler()
    train_data = scaler.fit_transform(train_data, feature_cols)
    test_data = scaler.transform(test_data, feature_cols)

    model = GaussianNaiveBayes().fit(train_data, feature_cols, "label")
    report = evaluate(model, test_data, feature_cols, "label")
    print(report)

    scores = cross_validate(dataset, feature_cols, "label", k=5)
    print(f"\nCross-validation scores: {[f'{s:.4f}' for s in scores]}")
    print(f"Mean CV accuracy: {sum(scores)/len(scores):.4f}")
